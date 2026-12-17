package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import kotlin.math.max
import kotlin.math.roundToInt

data class Scan(val image: Bitmap, val quality: Quality, val fromCamera: Boolean, val score: Double = 0.0) {
    // Only the live burst retains an OCR sample. Copies for the editor never inherit it.
    internal var refocus: List<FocusTarget> = emptyList()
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

    companion object {
        internal fun bitmap(
            source: ImageDecoder.Source, maxSide: Int = 2560, native: Boolean = false,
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
            val bitmap = bitmap(source, native = native)
            if (!automatic) return Scan(bitmap, inspect(bitmap), fromCamera)
            return processAutomatic(bitmap, fromCamera, retainAnalysis)
        }

        internal fun processAutomatic(bitmap: Bitmap, fromCamera: Boolean, retainAnalysis: Boolean): Scan {
            if (OpenCvRuntime.available) return automaticScan(bitmap, retainAnalysis = retainAnalysis)

            return Scan(bitmap, inspect(bitmap), fromCamera)
        }

        private fun inspect(image: Bitmap): Quality {
            val sample = DetailSample(image)
            return Sharpness.check(sample.gray, sample.width, sample.height)
        }
    }
}
