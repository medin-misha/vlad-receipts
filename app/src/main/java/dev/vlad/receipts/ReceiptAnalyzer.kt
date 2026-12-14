package dev.vlad.receipts

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.max

/** Runs on a single worker. Reuse buffers, sample only luminance and close even skipped frames. */
class ReceiptAnalyzer(
    step: BatchStep,
    previous: PreviewSample?,
    private val report: (AutoShutter.State, PreviewSample?) -> Unit
) : ImageAnalysis.Analyzer {
    private val detector = ReceiptDetector()
    private val shutter = AutoShutter(step, previous)
    private var gray = IntArray(0)
    private var lastTime = -1L
    private var lastState: AutoShutter.State? = null

    override fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (lastTime >= 0 && now - lastTime < 145) return
            lastTime = now
            val crop = image.cropRect
            val step = (max(crop.width(), crop.height()) + 639) / 640
            if (step < 1) return
            val w = crop.width() / step
            val h = crop.height() / step
            if (gray.size != w * h) gray = IntArray(w * h)
            val y = image.planes[0]
            readLuma(y.buffer, y.rowStride, y.pixelStride, crop.left, crop.top, step, w, h, gray)
            val status = detector.preview(gray, w, h, shutter, now)
            if (status != lastState) {
                lastState = status
                report(status, shutter.captured)
            }
        } catch (_: RuntimeException) {
            report(AutoShutter.State.REPOSITION, null)
        } finally {
            image.close()
        }
    }
}

internal fun readLuma(
    buffer: ByteBuffer, rowStride: Int, pixelStride: Int, left: Int, top: Int,
    step: Int, width: Int, height: Int, output: IntArray
) {
    val origin = buffer.position() + top * rowStride + left * pixelStride
    var dest = 0
    for (row in 0 until height) {
        var offset = origin + row * rowStride * step
        for (x in 0 until width) {
            output[dest++] = buffer.get(offset).toInt() and 255
            offset += pixelStride * step
        }
    }
}
