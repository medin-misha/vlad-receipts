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
    done: (List<ByteBuffer>) -> Unit
) {
    require(count in 1..2)
    val frames = ArrayList<ByteBuffer>(count)
    fun capture(remaining: Int) {
        captureFrame(camera, executor, active) { frame ->
            if (frame != null) frames.add(frame.jpeg())
            if (remaining > 1) capture(remaining - 1) else done(frames)
        }
    }
    capture(count)
}

internal suspend fun awaitFocus(
    timeoutMs: Long = 2_500, start: ((FocusResult) -> Unit) -> Unit
): FocusResult? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
        start { if (continuation.isActive) continuation.resume(it) }
    }
}

private suspend fun focusArea(
    camera: LifecycleCameraController, view: androidx.camera.view.PreviewView,
    target: FocusTarget, size: Float?, timing: CaptureClock?
): FocusResult? {
    val started = SystemClock.elapsedRealtime()
    val result = awaitFocus { done ->
        focusReceipt(camera, view, target, hold = true, meterExposure = false,
            meterSize = size, done = done)
    }
    timing?.refocused(started, SystemClock.elapsedRealtime())
    return result
}

private suspend fun expose(
    camera: LifecycleCameraController, executor: Executor, active: () -> Boolean, timing: CaptureClock?
): ByteBuffer? {
    if (!active()) return null
    return suspendCancellableCoroutine { continuation ->
        captureFrame(camera, executor, active, timing) { continuation.resume(it?.jpeg()) }
    }
}

internal suspend fun takeAutoBurst(
    camera: LifecycleCameraController, active: () -> Boolean,
    view: androidx.camera.view.PreviewView, resetLock: () -> Unit,
    pipeline: ShotPipeline, timing: CaptureClock
) {
    val executor = view.context.mainExecutor
    val first = expose(camera, executor, active, timing) ?: return
    val target = pipeline.assessFirst(first) ?: return
    if (!active()) return
    resetLock()
    try {
        if (focusArea(camera, view, target, null, timing) == FocusResult.SUCCESS) {
            expose(camera, executor, active, timing)?.let(pipeline::offer)
        }
    } finally {
        if (active()) camera.cameraControl?.cancelFocusAndMetering()
    }
}

/** The automatic shutter already metered the first area. Manual presses start
 * with their own AF request. Never count a missed AF callback as a sharp frame. */
internal suspend fun takeFocusSweep(
    camera: LifecycleCameraController, view: androidx.camera.view.PreviewView,
    sweep: FocusSweep, automatic: Boolean, active: () -> Boolean,
    pipeline: ShotPipeline, timing: CaptureClock?, progress: (Int) -> Unit
) {
    var offered = false
    suspend fun capture(): Boolean {
        val frame = expose(camera, view.context.mainExecutor, active, timing) ?: return false
        pipeline.offer(frame)
        offered = true
        return true
    }

    val received = sweep.capture(automatic, active, progress, focus = { target ->
        suspend fun lock() = focusArea(camera, view, target, sweep.meterSize, timing)
        if (offered) pipeline.focusNext(::lock) else lock()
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
    active: () -> Boolean, done: (List<ByteBuffer>) -> Unit
) {
    val frames = mutableListOf<ByteBuffer>()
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
