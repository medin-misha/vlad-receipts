package dev.vlad.receipts

import android.os.SystemClock
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.LifecycleCameraController
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal fun takeBurst(
    camera: LifecycleCameraController,
    executor: Executor,
    count: Int,
    active: () -> Boolean,
    done: (List<ByteArray>) -> Unit
) {
    require(count in 1..2)
    val frames = ArrayList<ByteArray>(count)
    fun capture(remaining: Int) {
        captureFrame(camera, executor, active) { frame ->
            if (frame != null) frames.add(frame.toByteArray())
            if (remaining > 1) capture(remaining - 1) else done(frames)
        }
    }
    capture(count)
}

internal fun takeAutoBurst(
    camera: LifecycleCameraController,
    executor: Executor,
    active: () -> Boolean,
    view: androidx.camera.view.PreviewView,
    resetLock: () -> Unit,
    pipeline: ShotPipeline,
    timing: CaptureClock,
    done: () -> Unit
) {
    fun retry() {
        captureFrame(camera, executor, active, timing) { frame ->
            if (frame != null) pipeline.offer(frame.jpeg())
            done()
        }
    }

    fun refocus(targets: List<FocusTarget>, index: Int) {
        if (index == targets.size) return done()
        val started = SystemClock.elapsedRealtime()
        focusReceipt(camera, view, targets[index], hold = true, meterExposure = false) { result ->
            if (!active()) return@focusReceipt
            timing.refocused(started, SystemClock.elapsedRealtime())
            if (result != FocusResult.SUCCESS) {
                if (result == FocusResult.UNSUPPORTED) retry() else refocus(targets, index + 1)
                return@focusReceipt
            }
            captureFrame(camera, executor, active, timing) { frame ->
                if (frame != null) pipeline.offer(frame.jpeg())
                refocus(targets, index + 1)
            }
        }
    }

    captureFrame(camera, executor, active, timing) { frame ->
        if (frame == null) retry()
        else pipeline.assessFirst(frame.jpeg()) { plan ->
            if (!active()) return@assessFirst
            when {
                plan.targets.isNotEmpty() -> {
                    resetLock()
                    refocus(plan.targets, 0)
                }
                plan.retry -> retry()
                else -> done()
            }
        }
    }
}

/** The automatic shutter already metered the first area. Manual presses start
 * with their own AF request. Never count a missed AF callback as a sharp frame. */
internal suspend fun takeFocusSweep(
    camera: LifecycleCameraController, view: androidx.camera.view.PreviewView,
    sweep: FocusSweep, automatic: Boolean, active: () -> Boolean,
    pipeline: ShotPipeline, timing: CaptureClock?, progress: (Int) -> Unit
) {
    suspend fun capture(): Boolean {
        val frame = suspendCancellableCoroutine<FrameStream?> { continuation ->
            captureFrame(camera, view.context.mainExecutor, active, timing) { continuation.resume(it) }
        } ?: return false
        pipeline.offer(frame.jpeg())
        return true
    }

    val received = sweep.capture(automatic, active, progress, focus = { target ->
        val started = SystemClock.elapsedRealtime()
        val result = withTimeoutOrNull(2_500) {
            suspendCancellableCoroutine<FocusResult> { continuation ->
                focusReceipt(camera, view, target, hold = true, meterExposure = false,
                    meterSize = sweep.meterSize) {
                    continuation.resume(it)
                }
            }
        }
        timing?.refocused(started, SystemClock.elapsedRealtime())
        result
    }, expose = ::capture)
    if (active() && !received) {
        camera.cameraControl?.cancelFocusAndMetering()
        capture()
    }
}

private class FrameStream : ByteArrayOutputStream() {
    // CameraX has finished writing by onImageSaved. Each exposure has its own stream.
    // Limit the view to the actual JPEG without copying it on the main thread.
    fun jpeg(): ByteBuffer = ByteBuffer.wrap(buf, 0, count).slice()
}

private fun captureFrame(
    camera: LifecycleCameraController,
    executor: Executor,
    active: () -> Boolean,
    timing: CaptureClock? = null,
    done: (FrameStream?) -> Unit
) {
    if (!active()) return
    val buffer = FrameStream()
    var finished = false
    fun complete(frame: FrameStream?) {
        if (finished || !active()) return
        finished = true
        timing?.received(SystemClock.elapsedRealtime(), frame != null)
        done(frame)
    }
    try {
        camera.takePicture(ImageCapture.OutputFileOptions.Builder(buffer).build(), executor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() {
                    if (!finished && active()) timing?.started(SystemClock.elapsedRealtime())
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) =
                    complete(buffer.takeIf { it.size() > 0 })

                override fun onError(exception: ImageCaptureException) = complete(null)
            })
    } catch (error: RuntimeException) {
        if (finished) throw error
        complete(null)
    }
}

/** One shutter press requests a near-top and a near-bottom reading on a fixed stand. */
internal fun takeFocusPair(
    camera: LifecycleCameraController, view: androidx.camera.view.PreviewView,
    active: () -> Boolean, done: (List<ByteArray>) -> Unit
) {
    val frames = mutableListOf<ByteArray>()
    fun part(y: Float) {
        focusReceipt(camera, view, FocusTarget(.36f, y)) { result ->
            if (!active()) return@focusReceipt
            if (result != FocusResult.SUCCESS) return@focusReceipt done(emptyList())
            takeBurst(camera, view.context.mainExecutor, 1, active) { photos ->
                if (photos.isEmpty()) return@takeBurst done(emptyList())
                frames.add(photos.first())
                if (frames.size == 2) done(frames) else part(.72f)
            }
        }
    }
    part(.28f)
}
