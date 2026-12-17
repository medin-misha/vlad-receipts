package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ReceiptCropTest {
    private val w = 400
    private val h = 560
    private val sheet = Paper(100, 60, 300, 500)

    private fun photo(table: Int = 60, left: (Int) -> Int = { sheet.left }) = IntArray(w * h) {
        val x = it % w
        val y = it / w
        when {
            y !in sheet.top until sheet.bottom || x !in left(y) until sheet.right -> table
            x in 126..277 && x % 9 < 4 && y in 80..479 && y % 22 < 8 -> 35
            else -> 228
        }
    }

    @Test fun smallBorderScalesOutwardsOnTheFullResolutionPhoto() {
        val image = photo()
        val crop = checkNotNull(receiptCrop(image, w, h))
        assertEquals(ReceiptCrop(Paper(95, 55, 305, 505)), crop)
        val large = checkNotNull(receiptCrop(image, w, h, 1201, 1681))
        assertEquals(Paper(285, 165, 916, 1516), large.bounds)
    }

    @Test fun bendsAreKeptEvenWhenTheEndsSuggestAStraightEdge() {
        for (span in listOf(70, 200)) {
            val image = photo { y -> 100 - maxOf(0, span - kotlin.math.abs(y - 280)) * 24 / span }
            val crop = checkNotNull(receiptCrop(image, w, h))
            assertEquals(0.0, crop.angle, .001)
            assertTrue(crop.bounds.left in 66..72)
            assertTrue(crop.bounds.right in 304..310)
        }
    }

    @Test fun brightFingerOnABowedSideOnlyWidensTheHiddenMargin() {
        val image = photo { y -> 100 - maxOf(0, 180 - kotlin.math.abs(y - 280)) / 9 }
        for (y in 250..310) for (x in 0..96) image[y * w + x] = 224
        val crop = checkNotNull(receiptCrop(image, w, h))
        assertTrue(crop.bounds.left in 68..75)
        assertTrue(crop.bounds.right in 304..306)
        val clipped = photo { y -> maxOf(0, kotlin.math.abs(y - 280) / 2 - 10) }
        assertNull(receiptCrop(clipped, w, h))
    }

    @Test fun tiltedPaperLosesTheTableWedgesButKeepsABorderAroundEveryPixel() {
        for (tilt in listOf(.16, -.16)) {
            val c = cos(tilt)
            val s = sin(tilt)
            val image = IntArray(w * h) {
                val dx = it % w + .5 - w / 2
                val dy = it / w + .5 - h / 2
                val x = c * dx + s * dy + 100
                val y = c * dy - s * dx + 220
                when {
                    x < 0 || x >= 200 || y < 0 || y >= 440 -> 60
                    x in 18.0..181.0 && x.toInt() % 9 < 4 && y.toInt() % 22 in 8..15 -> 35
                    else -> 228
                }
            }
            val crop = checkNotNull(receiptCrop(image, w, h))
            assertEquals(-tilt, crop.angle, .005)
            val box = crop.bounds
            assertTrue(box.width < 225 && box.height < 465)
            for (i in image.indices) if (image[i] != 60) {
                val x = i % w + .5
                val y = i / w + .5
                val u = cos(crop.angle) * x - sin(crop.angle) * y
                val v = sin(crop.angle) * x + cos(crop.angle) * y
                assertTrue(u in box.left + 4.0..box.right - 4.0 && v in box.top + 4.0..box.bottom - 4.0)
            }
        }
    }

    @Test fun uncertainEdgesAndDetachedPricesPreserveTheOriginal() {
        assertNull(receiptCrop(photo(222), w, h))
        assertNull(receiptCrop(IntArray(w * h) { 160 }, w, h))
        assertNull(receiptCrop(photo { 0 }, w, h))
        val prices = photo()
        for (y in 291..333) for (x in 321..370) {
            prices[y * w + x] = if (y % 14 < 6 && x % 7 < 3) 38 else 220
        }
        assertNull(receiptCrop(prices, w, h))
    }
}
