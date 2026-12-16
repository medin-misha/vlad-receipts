package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiptStitchTest {
    private val scores = FloatArray(11 * 20)

    @Test fun permitsASingleBroadPeak() {
        scores[11 * 8 + 4] = .86f
        scores[11 * 9 + 5] = .87f
        scores[11 * 3 + 5] = .6f
        assertEquals(5 to 9, stitchPeak(scores, 11))
    }

    @Test fun rejectsWeakOrRepeatedLines() {
        assertNull(stitchPeak(scores, 11))
        scores[11 * 4 + 8] = Float.NaN
        assertNull(stitchPeak(scores, 11))
        scores[11 * 4 + 8] = .53f
        assertNull(stitchPeak(scores, 11))
        scores[11 * 4 + 8] = .94f
        scores[11 * 16 + 8] = .9f
        assertNull(stitchPeak(scores, 11))
    }

    @Test fun rejectsAmbiguousHorizontalShiftEvenAcrossRowBoundary() {
        scores[10] = .88f
        scores[11] = .89f
        assertNull(stitchPeak(scores, 11))
    }
}
