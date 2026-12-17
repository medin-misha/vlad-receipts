package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import kotlin.math.max
import kotlin.math.roundToInt

data class Scan(val image: Bitmap, val quality: Quality, val fromCamera: Boolean, val score: Double = 0.0) {
    // Only the live burst retains an OCR sample. Copies for the editor never inherit it.
    internal var sharpRoll = false
    internal var lateSweep: FocusSweep? = null
    internal var blurSource: String? = null
    internal var analysis: TextSample? = null
    internal var detail: DetailSample? = null
    // The writer and OCR can start in either order. Both use the same validated
    // outline, including the veto for ink outside the contour.
    internal val crop: ReceiptCrop? by lazy {
        image.findCrop(outline?.paper, detail).also { detail = null }
    }
    internal var readAngle: Int? = null
    internal var outline: CaptureOutline? = null
    internal var recognizedArea: ReceiptDetector.Paper? = null

    internal fun takeAnalysis(): TextSample? = analysis.also { analysis = null }

    internal fun release() {
        detail = null
        takeAnalysis()?.close()
        image.recycle()
    }

    /** Only call before the selected shot is displayed, with no outstanding OCR reader. */
    internal fun forReview(): Scan {
        if (quality != Quality.CLEAR) return this
        val photo = crop?.let { image.renderCrop(it) } ?: image
        if (photo === image) return this
        release()
        return copy(image = photo)
    }

    fun rotated() = copy(image = image.turned(90))

    companion object {
        internal fun bitmap(
            source: ImageDecoder.Source, maxSide: Int = 2560, native: Boolean = false
        ): Bitmap =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                val longer = max(size.width, size.height)
                val limit = if (native) captureSide(size.width, size.height, Runtime.getRuntime().maxMemory())
                    else minOf(maxSide, longer)
                val scale = limit.toFloat() / longer
                if (scale < 1) decoder.setTargetSize(
                    (size.width * scale).roundToInt().coerceAtLeast(1),
                    (size.height * scale).roundToInt().coerceAtLeast(1)
                )
            }

        fun decode(
            source: ImageDecoder.Source, fromCamera: Boolean, automatic: Boolean = false,
            retainAnalysis: Boolean = false
        ): Scan {
            val native = automatic && OpenCvRuntime.available
            val bitmap = bitmap(source, native = native)
            if (!automatic) return inspect(bitmap, fromCamera)
            return processAutomatic(bitmap, fromCamera, retainAnalysis)
        }

        internal fun processAutomatic(
            bitmap: Bitmap, fromCamera: Boolean, retainAnalysis: Boolean, sweep: FocusSweep? = null
        ): Scan {
            if (OpenCvRuntime.available) return automaticScan(bitmap, retainAnalysis = retainAnalysis, sweep = sweep)

            return inspect(bitmap, fromCamera)
        }

        private fun inspect(image: Bitmap, fromCamera: Boolean): Scan {
            val sample = DetailSample(image)
            val area = ReceiptDetector(allowCurvedGrip = true).observe(sample.gray, sample.width, sample.height)
                .qualityArea(sample.width, sample.height)
            val quality = Sharpness.check(sample.gray, sample.width, sample.height, area)
            return Scan(image, quality, fromCamera).also {
                if (quality == Quality.CLEAR) {
                    it.detail = sample
                    it.outline = CaptureOutline(sample.width, sample.height, area, null)
                }
            }
        }
    }
}

/** A quarter turn rearranges pixels without scaling or interpolating the print. */
internal fun Bitmap.turned(degrees: Int): Bitmap {
    if (degrees == 0) return this
    require(degrees == 90 || degrees == 180 || degrees == 270)
    return Bitmap.createBitmap(this, 0, 0, width, height,
        Matrix().apply { setRotate(degrees.toFloat()) }, false)
}

/** The fast path can encode during recognition. Only ambiguous frames wait for
 * the OCR and duplicate check before deciding what can safely be discarded. */
internal suspend fun Scan.automaticPhoto(approval: suspend () -> Unit, debug: CameraDebugLog?): Bitmap {
    val frame = outline
    val output = crop?.let { image.renderCrop(it) } ?: image
    if (output !== image) {
        debug?.record("Crop contour ${image.width}x${image.height} -> ${output.width}x${output.height}")
        return output
    }
    if (frame != null && (frame.mask != null || frame.paper != null)) {
        approval()
        val crop = frame.confirmedCrop(image.width, image.height, recognizedArea)
        if (crop != null) {
            val result = image.renderCrop(crop)
            if (result !== image) {
                debug?.record("Crop OCR ${image.width}x${image.height} -> ${result.width}x${result.height}")
                return result
            }
        }
    }
    debug?.record("Crop full frame ${image.width}x${image.height} paper=${frame?.paper} mask=${frame?.mask}")
    return image
}

internal fun Bitmap.cropReceipt(): Bitmap = findCrop(null, null)?.let { renderCrop(it) } ?: this

private fun Bitmap.findCrop(
    verified: ReceiptDetector.Paper?, cached: DetailSample?
): ReceiptCrop? {
    return try {
        val sample = cached ?: DetailSample(this)
        receiptCrop(sample.gray, sample.width, sample.height, width, height, verified)
    } catch (_: OutOfMemoryError) {
        null
    }
}

private fun Bitmap.renderCrop(crop: ReceiptCrop): Bitmap {
    try {
        val box = crop.bounds
        if (crop.angle == 0.0) return Bitmap.createBitmap(this, box.left, box.top, box.width, box.height)
        val result = createBitmap(box.width, box.height)
        result.density = density
        Canvas(result).apply {
            translate(-box.left.toFloat(), -box.top.toFloat())
            rotate(Math.toDegrees(crop.angle).toFloat())
            drawBitmap(this@renderCrop, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return result
    } catch (_: OutOfMemoryError) {
        // The original can still be encoded when there is no room for a second raster.
        return this
    }
}
