package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import dev.vlad.receipts.ReceiptDetector.Paper
import org.opencv.android.Utils
import org.opencv.core.CvException
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import kotlin.math.roundToInt

internal const val TEXT_SIZE = 1700

private fun Bitmap.sample(side: Int): Bitmap {
    val ratio = side.toFloat() / maxOf(width, height)
    if (ratio >= 1) return this
    return scale(maxOf(1, (width * ratio).roundToInt()), maxOf(1, (height * ratio).roundToInt()))
}

/** Share one exact color/gray pair between zone scoring and recognition. */
internal class TextSample private constructor(source: Bitmap, val color: Bitmap) : Closeable {
    constructor(source: Bitmap) : this(source, source.sample(TEXT_SIZE))

    private val ownsColor = color !== source
    private var luminance: Mat? = null

    fun gray(): Mat {
        luminance?.let { return it }
        val result = Mat()
        luminance = result // close() also runs if conversion throws.
        Utils.bitmapToMat(color, result)
        Imgproc.cvtColor(result, result, Imgproc.COLOR_RGBA2GRAY)
        return result
    }

    fun reduced() = TextSample(color, color.sample(QUICK_TEXT_SIZE))

    fun rotated(angle: Int) = TextSample(color, Bitmap.createBitmap(color, 0, 0,
        color.width, color.height, Matrix().apply { setRotate(angle.toFloat()) }, true))

    override fun close() {
        luminance?.release()
        luminance = null
        if (ownsColor) color.recycle()
    }
}

internal class DetailSample(source: Bitmap) {
    val width: Int
    val height: Int
    val gray: IntArray

    init {
        val sample = source.sample(Sharpness.SAMPLE_SIZE)
        width = sample.width
        height = sample.height
        try {
            gray = sample.luma()
        } finally {
            if (sample !== source) sample.recycle()
        }
    }
}

internal fun Bitmap.luma(): IntArray {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return pixels.toLumaInPlace()
}

internal fun automaticScan(
    image: Bitmap, checkFrame: Boolean = true, retainAnalysis: Boolean = false, sweep: FocusSweep? = null,
    aligned: CaptureOutline? = null
): Scan {
    val detail = DetailSample(image)
    val gray = detail.gray
    val w = detail.width
    val h = detail.height
    // Keep the entire frame through shot selection and OCR. Only the archive writer crops it.
    var mask: Paper? = null
    val seen = if (checkFrame) CameraDetector { pixels, width, height ->
        ReceiptSegmentation.find(pixels, width, height).also { mask = it }
    }.observe(gray, w, h) else null
    if (seen?.clipped == true) return Scan(image, Quality.CLIPPED, true)
    val area = seen?.qualityArea(w, h) ?: aligned?.takeIf { it.w == w && it.h == h }?.paper
    val base = Sharpness.check(gray, w, h, area)
    val sheet = seen?.box
    val roll = sweep?.imagePaper(w, h) ?: seen?.focusArea ?: sheet?.takeIf { seen.printed && it.isLongRoll(w, h) }
    // Only a long roll first identified on the JPEG can request a second shot.
    val focus = if (sweep == null && roll != null && image.height >= image.width && image.height >= 720)
        AdaptiveFocus() else null
    if (base != Quality.CLEAR && !(base == Quality.BLURRY && roll != null)) return Scan(image, base, true)
    if (localGlare(gray, w, h, area ?: Paper(0, 0, w, h))) return Scan(image, Quality.BRIGHT, true)
    val quality = if (base == Quality.CLEAR && roll != null && blurryRollEnd(gray, w, h, roll))
        Quality.BLURRY else base
    val text = TextSample(image)
    var retained = false
    return try {
        val zones = zoneQuality(text.gray(), focus, area?.scaleOut(w, h, text.color.width, text.color.height))
        val scan = Scan(image, if (zones.blurry) Quality.BLURRY else quality, true, zones.score)
        scan.blurSource = when {
            base == Quality.BLURRY -> "detail"
            quality == Quality.BLURRY -> "roll end"
            zones.blurry -> "text zones"
            else -> null
        }
        scan.refocus = focus?.target()
        if (retainAnalysis && scan.quality == Quality.CLEAR) {
            scan.detail = detail
            scan.analysis = text
            retained = true
        }
        scan
    } catch (_: CvException) {
        Scan(image, quality, true)
    } finally {
        if (!retained) text.close()
    }.also { scan ->
        if (seen != null) {
            val paper = sheet?.takeIf { seen.printed && it.width < w && it.height < h }
            scan.outline = CaptureOutline(w, h, paper, mask)
        }
    }
}

internal class BlurredText : Exception()

internal fun readAutomatic(scan: Scan, client: TextRecognizer, debug: CameraDebugLog? = null): ReceiptText.Signature? =
    readAutomatic(scan.takeAnalysis() ?: TextSample(scan.image), client, debug) { lines, w, h, angle ->
        // Only geometry survives recognition. The writer reads it after approval.
        val boxes = lines.mapNotNull { it.boundingBox }
        if (boxes.size == lines.size) {
            val area = Paper(boxes.minOf { it.left }, boxes.minOf { it.top },
                boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
            scan.recognizedArea = area.unrotate(w, h, angle, scan.image.width, scan.image.height)
        }
    }

internal fun readAutomatic(image: Bitmap, client: TextRecognizer): ReceiptText.Signature? =
    readAutomatic(TextSample(image), client)

private fun Bitmap.plan(): OcrPlan {
    val probe = sample(480)
    return try {
        ocrPlan(probe.luma(), probe.width, probe.height)
    } finally {
        if (probe !== this) probe.recycle()
    }
}

private fun readAutomatic(
    sample: TextSample, client: TextRecognizer, debug: CameraDebugLog? = null,
    onRead: ((List<Text.Line>, Int, Int, Int) -> Unit)? = null
): ReceiptText.Signature? =
    sample.use {
        val tracing = BuildConfig.DEBUG || debug != null
        fun report(message: String) {
            if (BuildConfig.DEBUG) Log.d("ReceiptTiming", message)
            debug?.record(message)
        }
        val started = if (tracing) SystemClock.elapsedRealtime() else 0L
        val plan = sample.color.plan()
        if (tracing) report(
            "OCR plan=${SystemClock.elapsedRealtime() - started} ms angle=${plan.angles.first()} faint=${plan.faint}")
        val native = OpenCvRuntime.available
        for (angle in plan.angles) {
            val upright = if (angle == 0) sample else sample.rotated(angle)
            try {
                val color = upright.color
                val longSide = maxOf(color.width, color.height)
                // ML Kit requires at least 32 pixels along both axes.
                val reduce = angle == plan.angles.first() && longSide > QUICK_TEXT_SIZE &&
                    minOf(color.width, color.height) * QUICK_TEXT_SIZE >= 32 * longSide
                for (pass in plan.passes(reduce, native)) {
                    val working = if (pass.small) upright.reduced() else upright
                    try {
                        val attempt = if (tracing) SystemClock.elapsedRealtime() else 0L
                        val lines = try {
                            working.recognize(client, pass.ink)
                        } catch (error: CvException) {
                            // A failed contrast filter must not prevent a plain-color attempt.
                            if (pass.ink == OcrInk.COLOR) throw error
                            continue
                        }
                        if (tracing) report(
                            "OCR angle=$angle filter=${pass.ink} small=${pass.small} elapsed=${SystemClock.elapsedRealtime() - attempt} ms")
                        val signature = ReceiptText.signature(lines.map { it.text }) ?: continue
                        // A filtered or reduced image may hide blur. Check the original
                        // luminance at the same rotation, mapping boxes back to its scale.
                        val input = working.color
                        if (native && criticalLinesBlurry(upright.gray(), lines, input.width, input.height))
                            throw BlurredText()
                        onRead?.invoke(lines, input.width, input.height, angle)
                        return signature
                    } finally {
                        if (working !== upright) working.close()
                    }
                }
            } finally {
                if (upright !== sample) upright.close()
            }
        }
        null
    }

private fun TextSample.recognize(client: TextRecognizer, ink: OcrInk): List<Text.Line> {
    fun read(input: Bitmap) = Tasks.await(client.process(InputImage.fromBitmap(input, 0)))
        .textBlocks.flatMap { it.lines }
    if (ink == OcrInk.COLOR) return read(color)
    val copy = createBitmap(color.width, color.height)
    val output = Mat()
    return try {
        if (ink == OcrInk.ENHANCED) enhanceInk(gray(), output) else thresholdInk(gray(), output)
        Utils.matToBitmap(output, copy)
        read(copy)
    } finally {
        output.release()
        copy.recycle()
    }
}
