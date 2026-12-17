package dev.vlad.receipts

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.max

internal const val ANALYSIS_LONG_EDGE = 1280

/** Keep looking for a replacement even if the saved sheet is still in view. */
internal class AnalyzerCadence(lastSaveMs: Long? = null) {
    private val fastUntil = lastSaveMs?.plus(3_000L) ?: 0L
    private var lastTime = -1L

    fun accept(now: Long, state: AutoShutter.State?, paper: Boolean = false): Boolean {
        val active = when (state) {
            AutoShutter.State.FOCUSING, AutoShutter.State.EXPOSURE, AutoShutter.State.STEADY -> true
            AutoShutter.State.SEARCHING -> paper
            else -> false
        }
        val interval = if (active || now < fastUntil) 60L else 145L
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
    lastSaveMs: Long?,
    val debug: ((CameraDiagnostics) -> Unit)?,
    val guide: ((GuideOutline?) -> Unit)?,
    val automatic: Boolean,
    val zoom: AutoZoom?,
    val requestZoom: (Float) -> Unit,
    val report: (AutoShutter.State, PreviewSample?, FocusRequest?, Int, LensReading, CaptureClock) -> Unit
) {
    @Volatile private var manual: Pair<Long, FocusSweep>? = null

    fun manualSweep(now: Long) = manual?.takeIf { now - it.first in 0..400 }?.second

    fun updateSweep(now: Long, sweep: FocusSweep?, rotation: Int) {
        manual = sweep?.let { now to it.rotated(rotation) }
    }

    var zoomRequested = false
    var trace = debug?.let { CameraTrace() }
    val shutter = AutoShutter(previous, avoid, fixedLight)
    val timing = CaptureClock()
    val cadence = AnalyzerCadence(lastSaveMs)
    val segmentation = SegmentationCadence()
    var lastState: AutoShutter.State? = null
    var lastFocus: FocusRequest? = null
    var paper = false
    var rotation: Int? = null
}

/** CameraX keeps the same analyzer and buffers across the whole batch. A new
 * run is needed only after a shot, interruption or explicit duplicate reset. */
internal class ReceiptAnalyzer(private val lens: LensMonitor) : ImageAnalysis.Analyzer {
    private val detector = CameraDetector()
    private val probe = SmallReceiptProbe()
    private var gray = IntArray(0)
    @Volatile var run: AnalysisRun? = null

    override fun analyze(image: ImageProxy) {
        try {
            val current = run ?: return
            if (current.zoomRequested || current.shutter.captured != null) return
            val now = SystemClock.elapsedRealtime()
            if (!current.cadence.accept(now, current.lastState, current.paper)) return
            val crop = image.cropRect
            val step = (max(crop.width(), crop.height()) + ANALYSIS_LONG_EDGE - 1) / ANALYSIS_LONG_EDGE
            if (step < 1) return
            val w = crop.width() / step
            val h = crop.height() / step
            if (gray.size != w * h) gray = IntArray(w * h)
            val y = image.planes[0]
            readLuma(y.buffer, y.rowStride, y.pixelStride, crop.left, crop.top, step, w, h, gray)
            val detected = if (current.sections) detector.section(gray, w, h)
                else detector.observe(gray, w, h, current.segmentation, now)
            if (current !== run) return
            val ratio = current.zoom?.update(detected, gray, w, h, now) {
                detector.zoomHint ?: probe.find(gray, w, h, detected.box)
            }
            if (ratio != null) {
                // Ignore all frames until the camera acknowledges the new crop
                // and the viewfinder starts a fresh focus and stability window.
                current.zoomRequested = true
                current.requestZoom(ratio)
                return
            }
            val seen = current.zoom?.forCapture(detected) ?: detected
            val rotation = image.imageInfo.rotationDegrees
            val viewport = PreviewViewport(w, h, rotation)
            // Avoid starting an AF sweep just before the crop changes.
            if (!current.automatic || current.zoom?.framing == true) {
                val box = seen.focusArea ?: seen.box
                val sweep = if (!current.automatic && seen.printed && !seen.clipped && box != null)
                    FocusSweep.plan(gray, w, h, box, rotation = rotation) else null
                current.updateSweep(now, sweep, rotation)
                val outline = viewport.outline(gray, seen)
                current.lastState = AutoShutter.State.SEARCHING
                current.paper = outline != null || current.zoom?.framing == true
                current.guide?.invoke(outline)
                return
            }
            val reading = lens.sample(image.imageInfo.timestamp, now) {
                val box = seen.box
                seen.printed && !seen.clipped && box != null && TripodFrame.measure(gray, w, h, box) != null
            }
            val shutter = current.shutter
            if (current.rotation != null && current.rotation != rotation) {
                shutter.reorient()
                current.trace = current.debug?.let { CameraTrace() }
            }
            current.rotation = rotation
            val status = shutter.update(gray, w, h, seen, now, reading, rotation)
            current.updateSweep(now, shutter.focus?.sweep, rotation)
            current.paper = seen.visible || seen.printed
            val newFocus = shutter.focus !== current.lastFocus
            current.timing.preview(now, status, current.paper, newFocus && shutter.focus != null)
            current.trace?.sample(now, viewport, seen, detector.clippedSheet,
                status, shutter, reading, newFocus)?.let { current.debug?.invoke(it) }
            if (status != current.lastState || newFocus) {
                if (BuildConfig.DEBUG) Log.d("ReceiptTiming",
                    "$status pass=${shutter.focus?.pass} af=${reading.af} moving=${reading.moving} " +
                        "ae=${reading.ae} awb=${reading.awb} verified=${shutter.focus?.metadataConfirmed}")
                current.lastState = status
                current.lastFocus = shutter.focus
                current.report(status, shutter.captured, shutter.focus, rotation, reading, current.timing)
            }
            // Track movement even when neither the focus request nor the shutter state changes.
            current.guide?.invoke(viewport.outline(gray, seen))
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
