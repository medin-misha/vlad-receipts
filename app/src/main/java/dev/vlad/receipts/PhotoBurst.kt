package dev.vlad.receipts

import android.os.SystemClock
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.LifecycleCameraController
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executor

internal fun takeBurst(
    camera: LifecycleCameraController,
    executor: Executor,
    count: Int,
    active: () -> Boolean,
    done: (List<ByteArray>) -> Unit
) {
    val frames = ArrayList<ByteArray>(count)
    captureFrames(camera, executor, count, active, { frames.add(it.toByteArray()) }) { done(frames) }
}

internal fun takeAutoBurst(
    camera: LifecycleCameraController,
    executor: Executor,
    active: () -> Boolean,
    pipeline: ShotPipeline,
    timing: CaptureClock,
    done: () -> Unit
) {
    captureFrames(camera, executor, 2, active, { pipeline.offer(it.jpeg()) }, timing, done)
}

private class FrameStream : ByteArrayOutputStream() {
    // CameraX has finished writing by onImageSaved. Each exposure has its own stream.
    // Limit the view to the actual JPEG without copying it on the main thread.
    fun jpeg(): ByteBuffer = ByteBuffer.wrap(buf, 0, count).slice()
}

private fun captureFrames(
    camera: LifecycleCameraController,
    executor: Executor,
    count: Int,
    active: () -> Boolean,
    frame: (FrameStream) -> Unit,
    timing: CaptureClock? = null,
    done: () -> Unit
) {
    require(count in 1..2)

    fun capture(remaining: Int) {
        if (!active()) return
        if (remaining == 0) {
            done()
            return
        }
        val buffer = FrameStream()
        try {
            camera.takePicture(ImageCapture.OutputFileOptions.Builder(buffer).build(), executor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onCaptureStarted() {
                        if (active()) timing?.started(SystemClock.elapsedRealtime())
                    }

                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        if (!active()) return
                        if (buffer.size() > 0) frame(buffer)
                        capture(remaining - 1)
                    }

                    override fun onError(exception: ImageCaptureException) = capture(remaining - 1)
                })
        } catch (_: RuntimeException) {
            capture(remaining - 1)
        }
    }

    capture(count)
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
