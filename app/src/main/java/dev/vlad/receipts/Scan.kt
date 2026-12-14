package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.core.graphics.scale
import kotlin.math.max
import kotlin.math.roundToInt

data class Scan(val image: Bitmap, val quality: Quality, val fromCamera: Boolean) {
    fun rotated() = copy(
        image = Bitmap.createBitmap(image, 0, 0, image.width, image.height,
            Matrix().apply { postRotate(90f) }, true)
    )

    fun cropped(bounds: Rect): Scan {
        val part = Bitmap.createBitmap(image, bounds.left, bounds.top, bounds.width(), bounds.height())
        return copy(image = part, quality = inspect(part))
    }

    companion object {
        fun decode(source: ImageDecoder.Source, fromCamera: Boolean, automatic: Boolean = false): Scan {
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                val scale = ReceiptRectifier.MAX_SIDE.toFloat() / max(size.width, size.height)
                if (scale < 1) decoder.setTargetSize(
                    (size.width * scale).roundToInt().coerceAtLeast(1),
                    (size.height * scale).roundToInt().coerceAtLeast(1)
                )
            }
            if (!automatic) return Scan(bitmap, inspect(bitmap), fromCamera)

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
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, 0, w, h)
            if (sample !== image) sample.recycle()
            for (i in pixels.indices) {
                val rgb = pixels[i]
                val red = (rgb shr 16) and 255
                val green = (rgb shr 8) and 255
                val blue = rgb and 255
                pixels[i] = (77 * red + 150 * green + 29 * blue) shr 8
            }
            return Sharpness.check(pixels, w, h)
        }
    }
}
