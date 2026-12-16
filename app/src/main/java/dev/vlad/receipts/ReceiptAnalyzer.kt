package dev.vlad.receipts

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.max

/** Increase sampling only after detecting a candidate sheet. */
internal class AnalyzerCadence {
    private var lastTime = -1L

    fun accept(now: Long, state: AutoShutter.State?, paper: Boolean = false): Boolean {
        val interval = when (state) {
            AutoShutter.State.FOCUSING, AutoShutter.State.EXPOSURE, AutoShutter.State.STEADY -> 60L
            AutoShutter.State.SEARCHING -> if (paper) 60L else 145L
            else -> 145L
        }
        if (lastTime >= 0 && now - lastTime < interval) return false
        lastTime = now
        return true
    }
}

internal class AnalysisRun(
    previous: PreviewSample?,
    val sections: Boolean,
    avoid: FocusTarget?,
    fixedLight: FixedLight?,
    val report: (AutoShutter.State, PreviewSample?, FocusRequest?, Int, LensReading, CaptureClock) -> Unit
) {
    val shutter = AutoShutter(previous, avoid, fixedLight)
    val timing = CaptureClock()
    val cadence = AnalyzerCadence()
    var lastState: AutoShutter.State? = null
    var lastFocus: FocusRequest? = null
    var paper = false
    var rotation: Int? = null
}

/** CameraX keeps the same analyzer and buffers across the whole batch. A new
 * run is needed only after a shot, interruption or explicit duplicate reset. */
internal class ReceiptAnalyzer(private val lens: LensMonitor) : ImageAnalysis.Analyzer {
    private val detector = ReceiptDetector()
    private var gray = IntArray(0)
    @Volatile var run: AnalysisRun? = null

    override fun analyze(image: ImageProxy) {
        try {
            val current = run ?: return
            if (current.shutter.captured != null) return
            val now = SystemClock.elapsedRealtime()
            if (!current.cadence.accept(now, current.lastState, current.paper)) return
            val crop = image.cropRect
            val step = (max(crop.width(), crop.height()) + 639) / 640
            if (step < 1) return
            val w = crop.width() / step
            val h = crop.height() / step
            if (gray.size != w * h) gray = IntArray(w * h)
            val y = image.planes[0]
            readLuma(y.buffer, y.rowStride, y.pixelStride, crop.left, crop.top, step, w, h, gray)
            val seen = if (current.sections) detector.section(gray, w, h)
                else detector.observe(gray, w, h, PaperContour::find)
            if (current !== run) return
            val reading = lens.sample(image.imageInfo.timestamp, now) {
                val box = seen.box
                seen.printed && !seen.clipped && box != null && TripodFrame.measure(gray, w, h, box) != null
            }
            val rotation = image.imageInfo.rotationDegrees
            val shutter = current.shutter
            if (current.rotation != null && current.rotation != rotation) shutter.reorient()
            current.rotation = rotation
            val status = shutter.update(gray, w, h, seen, now, reading)
            current.paper = seen.visible || seen.printed
            val newFocus = shutter.focus !== current.lastFocus
            current.timing.preview(now, status, current.paper, newFocus && shutter.focus != null)
            if (status != current.lastState || newFocus) {
                if (BuildConfig.DEBUG) Log.d("ReceiptTiming",
                    "$status pass=${shutter.focus?.pass} af=${reading.af} moving=${reading.moving} " +
                        "ae=${reading.ae} awb=${reading.awb} verified=${shutter.focus?.metadataConfirmed}")
                current.lastState = status
                current.lastFocus = shutter.focus
                current.report(status, shutter.captured, shutter.focus, rotation, reading, current.timing)
            }
        } catch (error: RuntimeException) {
            Log.w("ReceiptAnalyzer", "Skipping an unreadable preview frame", error)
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
