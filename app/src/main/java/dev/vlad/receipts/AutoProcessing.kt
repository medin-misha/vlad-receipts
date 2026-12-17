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

    constructor(source: Bitmap, box: Paper) : this(source, Bitmap.createBitmap(
        source, box.left, box.top, box.width, box.height, Matrix().apply {
            val scale = minOf(1f, TEXT_SIZE.toFloat() / maxOf(box.width, box.height))
            setScale(scale, scale)
        }, true
    ))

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

// Require agreement of the physical paper edges between preview and JPEG.
private fun Paper.agreesWith(planned: Paper): Boolean {
    val dx = width / 10
    val dy = height / 10
    return planned.left in left - dx..left + dx && planned.right in right - dx..right + dx &&
        planned.top in top - dy..top + dy && planned.bottom in bottom - dy..bottom + dy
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
    val region = area ?: Paper(0, 0, w, h)
    val qr = QrRegion.find(gray, w, region)
    val base = Sharpness.check(gray, w, h, area, qr)
    val sheet = seen?.box
    val roll = sweep?.imagePaper(w, h) ?: seen?.focusArea ?: sheet?.takeIf { seen.printed && it.isLongRoll(w, h) }
    if (base != Quality.CLEAR && !(base == Quality.BLURRY && roll != null)) return Scan(image, base, true)
    if (localGlare(gray, w, h, region)) return Scan(image, Quality.BRIGHT, true)
    val ends = if (base == Quality.CLEAR && roll != null) rollDetail(gray, w, h, roll, qr) else null
    val quality = if (ends == RollDetail.SOFT_END) Quality.BLURRY else base
    val text = TextSample(image)
    var retained = false
    return try {
        val zones = zoneQuality(text.gray(), area?.scaleOut(w, h, text.color.width, text.color.height),
            qr?.scaled(text.color.width.toFloat() / w, text.color.height.toFloat() / h))
        val scan = Scan(image, if (zones.blurry) Quality.BLURRY else quality, true, zones.score)
        scan.blurSource = when {
            base == Quality.BLURRY -> "detail"
            quality == Quality.BLURRY -> "roll end"
            zones.blurry -> "text zones"
            else -> null
        }
        scan.sharpRoll = ends == RollDetail.SHARP && scan.quality == Quality.CLEAR &&
            zones.score >= 40 && area != null && area.isLongRoll(w, h) && roll != null && area.agreesWith(roll)
        if (retainAnalysis && sweep == null && roll != null) {
            scan.lateSweep = FocusSweep.plan(gray, w, h, roll)
        }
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

internal fun readAutomatic(
    scan: Scan, client: TextRecognizer, debug: CameraDebugLog? = null, previousAngle: Int? = null
): ReceiptText.Signature? = (scan.takeAnalysis() ?: TextSample(scan.image)).use { full ->
    val image = scan.image
    // ML Kit may read rotated text directly. Its line angles are relative to
    // the OCR sample, while the archive needs the turn from the original JPEG.
    fun recordDirection(lines: List<Text.Line>, angle: Int) {
        val correction = readingRotation(lines.map { it.angle }, fallback = 0)
        scan.readAngle = (angle + correction) % 360
        debug?.record("JPEG orientation ${scan.readAngle} degrees")
    }
    val box = scan.crop?.sourceBounds
    // Try one bounded pass only when it removes substantial background. A weak
    // contour or a failed read always retains the full-frame recognition path.
    if (box != null && minOf(box.width, box.height) >= 48 &&
        box.width.toLong() * box.height * 4 < image.width.toLong() * image.height * 3 &&
        minOf(box.width, box.height) * TEXT_SIZE >= 32 * maxOf(box.width, box.height)) {
        val region = try { TextSample(image, box) } catch (_: OutOfMemoryError) { null }
        region?.use {
            val result = recognizeText(it, client, debug, previousAngle, regionOnly = true) { lines, _, _, angle ->
                // Partial OCR must never authorize an otherwise unverified archive crop.
                recordDirection(lines, angle)
            }
            if (result != null) return result
        }
    }
    recognizeText(full, client, debug, previousAngle) { lines, w, h, angle ->
        recordDirection(lines, angle)
        // Only geometry survives recognition. The writer reads it after approval.
        val boxes = lines.mapNotNull { it.boundingBox }
        if (boxes.size == lines.size) {
            val area = Paper(boxes.minOf { it.left }, boxes.minOf { it.top },
                boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
            scan.recognizedArea = area.unrotate(w, h, angle, scan.image.width, scan.image.height)
        }
    }
}

internal fun readAutomatic(image: Bitmap, client: TextRecognizer): ReceiptText.Signature? =
    TextSample(image).use { recognizeText(it, client) }

private fun Bitmap.plan(): OcrPlan {
    val probe = sample(480)
    return try {
        ocrPlan(probe.luma(), probe.width, probe.height)
    } finally {
        if (probe !== this) probe.recycle()
    }
}

private fun recognizeText(
    sample: TextSample, client: TextRecognizer, debug: CameraDebugLog? = null,
    previousAngle: Int? = null, regionOnly: Boolean = false,
    onRead: ((List<Text.Line>, Int, Int, Int) -> Unit)? = null
): ReceiptText.Signature? {
    val tracing = BuildConfig.DEBUG || debug != null
    fun report(message: String) {
        if (BuildConfig.DEBUG) Log.d("ReceiptTiming", message)
        debug?.record(message)
    }
    val started = if (tracing) SystemClock.elapsedRealtime() else 0L
    val plan = sample.color.plan().prefer(previousAngle)
    if (tracing) report(
        "OCR region=$regionOnly size=${sample.color.width}x${sample.color.height} " +
            "plan=${SystemClock.elapsedRealtime() - started} ms angle=${plan.angles.first()} faint=${plan.faint}")
    val native = OpenCvRuntime.available
    for (angle in if (regionOnly) plan.angles.take(1) else plan.angles) {
        val upright = if (angle == 0) sample else sample.rotated(angle)
        try {
            val color = upright.color
            val reduce = angle == plan.angles.first() && quickOcrFits(color.width, color.height)
            val passes = plan.passes(reduce, native)
            for (pass in if (regionOnly) passes.take(1) else passes) {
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
    return null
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
