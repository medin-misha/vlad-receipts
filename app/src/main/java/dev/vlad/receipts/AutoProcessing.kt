package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import org.opencv.android.Utils
import org.opencv.core.CvException
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import kotlin.math.roundToInt

private const val TEXT_SIZE = 1700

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

    fun rotated(angle: Int) = TextSample(color, Bitmap.createBitmap(color, 0, 0,
        color.width, color.height, Matrix().apply { setRotate(angle.toFloat()) }, true))

    override fun close() {
        luminance?.release()
        luminance = null
        if (ownsColor) color.recycle()
    }
}

private class DetailSample(source: Bitmap) {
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

/** Detect on a small copy, then sample the original only once to correct perspective. */
private fun corrected(source: Bitmap, detail: DetailSample): Bitmap? {
    val w = detail.width
    val h = detail.height
    val gray = detail.gray
    val detector = ReceiptDetector()
    val seen = detector.observe(gray, w, h, PaperContour::find)
    if (seen.clipped) return null
    val sheet = seen.box ?: return source
    if (!seen.printed || sheet.width == w || sheet.height == h) return source
    val points = safeCorners(gray, w, h, sheet)
    for (i in points.indices step 2) {
        points[i] = (points[i] * source.width / w).coerceIn(0f, source.width.toFloat())
        points[i + 1] = (points[i + 1] * source.height / h).coerceIn(0f, source.height.toFloat())
    }
    return warpReceipt(source, points) ?: source
}

internal fun Bitmap.luma(): IntArray {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    for (i in pixels.indices) {
        val rgb = pixels[i]
        pixels[i] = (77 * ((rgb shr 16) and 255) + 150 * ((rgb shr 8) and 255) +
            29 * (rgb and 255)) shr 8
    }
    return pixels
}

internal fun automaticScan(source: Bitmap, crop: Boolean = true, retainAnalysis: Boolean = false): Scan {
    val initial = DetailSample(source)
    val image = if (crop) corrected(source, initial) else source
    if (image == null) return Scan(source, Quality.CLIPPED, true)
    if (image !== source) source.recycle()
    // Reuse the detector's sample unless geometry changed.
    val detail = if (image === source) initial else DetailSample(image)
    val gray = detail.gray
    val w = detail.width
    val h = detail.height
    val base = Sharpness.check(gray, w, h)
    if (base != Quality.CLEAR) return Scan(image, base, true)
    if (localGlare(gray, w, h)) return Scan(image, Quality.BRIGHT, true)
    val text = TextSample(image)
    var retained = false
    return try {
        val zones = zoneQuality(text.gray())
        val scan = Scan(image, if (zones.blurry) Quality.BLURRY else Quality.CLEAR, true, zones.score)
        if (retainAnalysis && !zones.blurry) {
            scan.analysis = text
            retained = true
        }
        scan
    } catch (_: CvException) {
        Scan(image, base, true)
    } finally {
        if (!retained) text.close()
    }
}

internal class BlurredText : Exception()

internal fun readAutomatic(scan: Scan, client: TextRecognizer): ReceiptText.Signature? =
    readAutomatic(scan.takeAnalysis() ?: TextSample(scan.image), client)

internal fun readAutomatic(image: Bitmap, client: TextRecognizer): ReceiptText.Signature? =
    readAutomatic(TextSample(image), client)

/** Keep OCR coordinates in the same orientation as the original grayscale sample. */
private fun readAutomatic(sample: TextSample, client: TextRecognizer): ReceiptText.Signature? {
    try {
        val angles = if (sample.color.width > sample.color.height) intArrayOf(0, 90, 270) else intArrayOf(0)
        for (angle in angles) {
            val upright = if (angle == 0) sample else sample.rotated(angle)
            try {
                fun recognize(input: Bitmap, gray: Mat?): ReceiptText.Signature? {
                    val text = Tasks.await(client.process(InputImage.fromBitmap(input, 0)))
                    val lines = text.textBlocks.flatMap { it.lines }
                    val result = ReceiptText.signature(lines.map { it.text }) ?: return null
                    // Always measure the photograph. A thresholded copy has artificial hard edges.
                    if (gray != null && criticalLinesBlurry(gray, lines)) throw BlurredText()
                    return result
                }
                if (!OpenCvRuntime.available) {
                    recognize(upright.color, null)?.let { return it }
                    continue
                }
                val gray = upright.gray()
                recognize(upright.color, gray)?.let { return it }
                val copy = createBitmap(upright.color.width, upright.color.height)
                val output = Mat()
                try {
                    for (enhance in listOf(::enhanceInk, ::thresholdInk)) {
                        enhance(gray, output)
                        Utils.matToBitmap(output, copy)
                        recognize(copy, gray)?.let { return it }
                    }
                } finally {
                    copy.recycle()
                    output.release()
                }
            } finally {
                if (upright !== sample) upright.close()
            }
        }
        return null
    } finally {
        sample.close()
    }
}
