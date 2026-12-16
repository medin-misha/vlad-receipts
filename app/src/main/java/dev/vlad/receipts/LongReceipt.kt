package dev.vlad.receipts

import android.graphics.Bitmap

internal class LongReceipt {
    var image: Bitmap? = null
        private set
    var count: Int = 0
        private set

    /** Принимает кадр во владение даже при неудачной склейке. */
    fun append(next: Bitmap): Boolean {
        val previous = image
        if (next === previous || next.isRecycled) return false
        if (previous == null) {
            image = next
        } else {
            val stitched = try {
                stitchReceipt(previous, next) ?: return false
            } finally {
                next.recycle()
            }
            image = stitched
            previous.recycle()
        }
        count++
        return true
    }

    /** Передаёт итоговое изображение вызывающему и начинает новый чек. */
    fun finish(): Bitmap? {
        val result = image
        image = null
        count = 0
        return result
    }

    fun clear() {
        finish()?.recycle()
    }
}
