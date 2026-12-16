package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CriticalLinesTest {
    private fun box(text: String, y: Int, x: Int = 0, height: Int = 24) =
        CriticalRegion(text, x, y, x + 84, y + height)

    @Test fun motionCanLeaveOneAxisSharp() {
        assertEquals(StrokeBlur.SEVERE, strokeBlur(DirectionalEdges(25.0, 115.0, 920.0), 540.0))
        assertEquals(StrokeBlur.SEVERE, strokeBlur(DirectionalEdges(115.0, 25.0, 920.0), 540.0))
        assertEquals(StrokeBlur.MODERATE, strokeBlur(DirectionalEdges(38.0, 100.0, 800.0), 420.0))
    }

    @Test fun faintSharpPrintAndEmptyRegionsDoNotCountAsBlur() {
        assertEquals(StrokeBlur.NONE, strokeBlur(DirectionalEdges(0.0, 0.0, 0.0), 0.0))
        assertEquals(StrokeBlur.NONE, strokeBlur(DirectionalEdges(0.0, 120.0, 630.0), 80.0))
        val faint = DirectionalEdges(30.0, 33.0, 180.0)
        assertEquals(StrokeBlur.NONE, strokeBlur(faint, 45.0))
        assertEquals(StrokeBlur.SEVERE, strokeBlur(faint, 7.0))
    }

    @Test fun onlySevereBlurOfTheTotalPriceIsEnoughByItself() {
        val label = box("SUMME", 100)
        val price = box("12,80", 102, x = 440)
        val row = listOf(price, label)
        assertTrue(criticalRegionsBlurry(row, 18) {
            if (it == price) StrokeBlur.SEVERE else StrokeBlur.NONE
        })
        assertFalse(criticalRegionsBlurry(row, 18) {
            if (it == label) StrokeBlur.SEVERE else StrokeBlur.MODERATE
        })
        assertFalse(criticalRegionsBlurry(listOf(label, box("12,80", 140)), 18) {
            if (it == label) StrokeBlur.NONE else StrokeBlur.SEVERE
        })
    }

    @Test fun separateRowsAreRequiredForDatesPricesAndFinePrint() {
        val date = box("14.12.2026", 40)
        val price = box("3.70", 94)
        val small = box("VAT42", 160, height = 14)
        assertTrue(criticalRegionsBlurry(listOf(date, price), 18) { StrokeBlur.MODERATE })
        assertTrue(criticalRegionsBlurry(listOf(small, price), 18) { StrokeBlur.MODERATE })
        assertFalse(criticalRegionsBlurry(listOf(price, box("4.10", 96, 260)), 18) { StrokeBlur.SEVERE })
    }

    @Test fun missingOrUnusableTextIsInconclusive() {
        val regions = listOf(box("Shop", 4), box("EUR", 48, height = 14), box("4.10", 86, height = 5))
        assertFalse(criticalRegionsBlurry(emptyList(), 18) { error("No text") })
        assertFalse(criticalRegionsBlurry(regions, 18) { error("No usable region") })
    }
}
