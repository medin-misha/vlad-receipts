package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class SafeCornersTest {
    private val w = 900
    private val h = 1200

    private fun receipt(left: (Int) -> Int) = IntArray(w * h) {
        val x = it % w
        val y = it / w - 100
        when {
            y !in 0 until 1000 || x !in left(y) until 700 -> 50
            x in 280..640 && x % 9 < 3 && y in 40..960 && y % 32 < 12 -> 32
            else -> 232
        }
    }

    private fun corrected(gray: IntArray): ReceiptRectifier.Result {
        val frame = IntArray(gray.size) { -0x1000000 or (gray[it] * 0x010101) }
        return requireNotNull(ReceiptRectifier.correct(frame, w, h))
    }

    @Test fun tiltedSideKeepsTheOutsideMarginEvenAtAnUnexpectedBend() {
        for (bend in listOf(0, 20)) {
            val gray = receipt { y -> 200 - (y + 5) / 10 - if (y in 450..549) bend else 0 }
            val result = corrected(gray)
            assertFalse(result.padded)
            assertTableMargin(result, 50)
            val row = result.height / 2
            val start = row * result.width
            val first = (0 until result.width).first { (result.pixels[start + it] and 255) > 140 }
            assertTrue("Unexpected margin $first", first in 15..18)
        }
    }

    @Test fun unevenEdgeKeepsTheWholePaddedBox() {
        val result = corrected(receipt { y -> 200 + y % 47 })
        assertArrayEquals(floatArrayOf(185f, 85f, 715f, 85f, 715f, 1115f, 185f, 1115f),
            result.corners, 0f)
        assertTableMargin(result, 50)
    }

    @Test fun smallBulgeOutsideTheFittedLineIsPreserved() {
        val gray = receipt { y -> if (y in 450..549) 186 else 200 }
        val box = requireNotNull(ReceiptDetector().find(gray, w, h))
        assertNotNull(ReceiptCorners.find(gray, w, h, box))
        val result = corrected(gray)
        assertArrayEquals(floatArrayOf(171f, 85f, 715f, 85f, 715f, 1115f, 171f, 1115f),
            result.corners, 0f)
        assertTableMargin(result, 50)
    }

    @Test fun eachMarginStopsAtItsOwnFrameBoundary() {
        val box = ReceiptDetector.Paper(2, 3, 780, 1197)
        assertEquals(ReceiptDetector.Paper(0, 0, 795, 1200), box.withMargin(w, h, w, h))
    }
}

internal fun assertTableMargin(result: ReceiptRectifier.Result, table: Int) {
    for (i in result.pixels.indices) {
        val x = i % result.width
        val y = i / result.width
        if (x in 15 until result.width - 15 && y in 15 until result.height - 15) continue
        val value = result.pixels[i] and 255
        if (value != table) fail("Expected table $table at ($x, $y), got $value in ${result.width} × ${result.height}")
    }
}
