package dev.vlad.receipts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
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

    @Test fun tiltedSideKeepsTheSameOutsideMarginAtBothEnds() {
        val gray = receipt { y -> 200 - (y + 5) / 10 }
        val box = requireNotNull(ReceiptDetector().find(gray, w, h))
        // The slanted side runs from (200, 100) to (100, 1100). Offset all sides by 4.2 px.
        assertArrayEquals(floatArrayOf(196.2f, 95.8f, 704.2f, 95.8f, 704.2f, 1104.2f, 95.36f, 1104.2f),
            safeCorners(gray, w, h, box), .15f)
    }

    @Test fun unevenEdgeKeepsTheWholePaddedBox() {
        val gray = receipt { y -> 200 + y % 47 }
        val box = requireNotNull(ReceiptDetector().find(gray, w, h))
        assertArrayEquals(floatArrayOf(159f, 59f, 741f, 59f, 741f, 1141f, 159f, 1141f),
            safeCorners(gray, w, h, box), 0f)
    }

    @Test fun smallBulgeOutsideTheFittedLineIsPreserved() {
        val gray = receipt { y -> if (y in 450..549) 186 else 200 }
        val box = requireNotNull(ReceiptDetector().find(gray, w, h))
        assertNotNull(ReceiptCorners.find(gray, w, h, box))
        assertArrayEquals(floatArrayOf(144f, 58f, 742f, 58f, 742f, 1142f, 144f, 1142f),
            safeCorners(gray, w, h, box), 0f)
    }

    @Test fun bothMarginsStopAtTheOuterPixelBoundaries() {
        val box = ReceiptDetector.Paper(2, 3, 898, 1197)
        val gray = IntArray(w * h) {
            if (it % w in box.left until box.right && it / w in box.top until box.bottom) 232 else 50
        }
        val frame = floatArrayOf(0f, 0f, 900f, 0f, 900f, 1200f, 0f, 1200f)
        assertArrayEquals(frame, safeCorners(gray, w, h, box), 0f)
        gray.fill(232)
        assertArrayEquals(frame, safeCorners(gray, w, h, box), 0f)
    }
}
