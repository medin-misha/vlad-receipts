package dev.vlad.receipts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlareTest {
    private val w = 600
    private val h = 1200

    private fun glare(paper: Int = 220, gutter: Boolean = false, spot: (Int, Int) -> Boolean): Boolean {
        val gray = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                spot(x, y) -> 255
                x !in 80..519 || gutter && x in 220..379 -> paper
                y % 38 < 16 && x % 14 < 4 -> 45
                else -> paper
            }
        }
        return localGlare(gray, w, h)
    }

    @Test fun reflectionOnTheTableIsOutsideTheDocument() {
        val gray = IntArray(w * h) {
            val x = it % w
            val y = it / w
            if (x in 120..239 && y in 540..659) 255 else if (y % 38 < 16 && x % 14 < 4) 45 else 220
        }
        assertTrue(localGlare(gray, w, h))
        assertFalse(localGlare(gray, w, h, ReceiptDetector.Paper(260, 100, 560, 1100)))
    }

    @Test fun clippedSpotInterruptsSeveralLinesOfPrint() {
        assertTrue(glare { x, y -> (x - 295) * (x - 295) + (y - 605) * (y - 605) < 60 * 60 })
        assertFalse(glare { x, y -> x in 285..305 && y in 595..615 })
    }

    @Test fun whitePaperAndBrightMarginsAreHarmless() {
        assertFalse(glare(paper = 255) { x, y -> x in 240..359 && y in 540..659 })
        assertFalse(glare { x, _ -> x < 80 })
        assertFalse(glare { _, y -> y < 150 })
    }

    @Test fun highlightInBlankGutterDoesNotObscurePrint() {
        assertFalse(glare(gutter = true) { x, y -> x in 240..359 && y in 540..659 })
    }
}
