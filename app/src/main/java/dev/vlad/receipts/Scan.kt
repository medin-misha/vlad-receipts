package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.core.graphics.scale
import kotlin.math.max
import kotlin.math.roundToInt

data class Scan(val image: Bitmap, val quality: Quality, val fromCamera: Boolean, val score: Double = 0.0) {
    // Only the live burst retains an OCR sample. Copies for the editor never inherit it.
    internal var refocus: List<FocusTarget> = emptyList()
    internal var rectified = false
    internal var analysis: TextSample? = null

    internal fun takeAnalysis(): TextSample? = analysis.also { analysis = null }

    internal fun release() {
        takeAnalysis()?.close()
        image.recycle()
    }

    fun rotated() = copy(
        image = Bitmap.createBitmap(image, 0, 0, image.width, image.height,
            Matrix().apply { postRotate(90f) }, true)
    )

    fun cropped(bounds: Rect): Scan {
        val part = Bitmap.createBitmap(image, bounds.left, bounds.top, bounds.width(), bounds.height())
        return copy(image = part, quality = inspect(part))
    }

    companion object {
        internal fun bitmap(
            source: ImageDecoder.Source, maxSide: Int, native: Boolean = false,
            limitSide: (Int) -> Int = { it }
        ): Bitmap =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                val longer = max(size.width, size.height)
                val limit = if (native) captureSide(size.width, size.height, Runtime.getRuntime().maxMemory())
                    else minOf(maxSide, longer)
                val scale = limitSide(limit).toFloat() / longer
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
            val bitmap = bitmap(source, ReceiptRectifier.MAX_SIDE, native)
            if (!automatic) return Scan(bitmap, inspect(bitmap), fromCamera)
            return processAutomatic(bitmap, fromCamera, retainAnalysis)
        }

        internal fun processAutomatic(bitmap: Bitmap, fromCamera: Boolean, retainAnalysis: Boolean): Scan {
            if (OpenCvRuntime.available) return automaticScan(bitmap, retainAnalysis = retainAnalysis)

            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val corrected = ReceiptRectifier.correct(pixels, w, h)
                // Without reliable bounds leave the whole frame for OCR verification.
                ?: return Scan(bitmap, inspect(bitmap), fromCamera)
            bitmap.recycle()
            val output = Bitmap.createBitmap(corrected.pixels, corrected.width, corrected.height,
                Bitmap.Config.ARGB_8888)
            return Scan(output, corrected.quality, fromCamera)
        }

        private fun inspect(image: Bitmap): Quality {
            val scale = (Sharpness.SAMPLE_SIZE.toFloat() / max(image.width, image.height)).coerceAtMost(1f)
            val w = (image.width * scale).roundToInt().coerceAtLeast(1)
            val h = (image.height * scale).roundToInt().coerceAtLeast(1)
            val sample = image.scale(w, h)
            val pixels = sample.luma()
            if (sample !== image) sample.recycle()
            return Sharpness.check(pixels, w, h)
        }
    }
}
