package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class OcrPlanTest {
    private fun page(width: Int, height: Int, sideways: Boolean, ink: Int = 33) =
        IntArray(width * height) {
            val x = if (sideways) it / width else it % width
            val y = if (sideways) it % width else it / width
            if (x % 6 < 3 && y % 24 < 8) ink else 230
        }

    @Test fun printDirectionTakesPrecedenceOverPageAspect() {
        for ((w, h) in listOf(160 to 240, 240 to 160)) {
            val upright = ocrPlan(page(w, h, false), w, h)
            assertEquals(0, upright.angles.first())
            assertFalse(upright.faint)
            val rotated = ocrPlan(page(w, h, true), w, h)
            assertEquals(listOf(90, 270, 0, 180), rotated.angles)
        }
    }

    @Test fun contrastPicksQuickPassAndKeepsAllFallbacks() {
        for (faint in listOf(false, true)) {
            val plan = ocrPlan(page(180, 240, false, if (faint) 200 else 30), 180, 240)
            assertEquals(faint, plan.faint)
            val attempts = plan.passes(canReduce = true, filters = true)
            assertEquals(OcrPass(true, if (faint) OcrInk.ENHANCED else OcrInk.COLOR), attempts.first())
            val full = plan.passes(canReduce = false, filters = true)
            assertEquals(full, attempts.drop(1))
            assertEquals(3, full.size)
            assertEquals(OcrInk.entries.toSet(), full.map { it.ink }.toSet())
            assertTrue(full.none { it.small })
        }
    }

    @Test fun uninformativeWideImageRetainsRotationsAndWorksWithoutOpenCv() {
        val plan = ocrPlan(IntArray(160 * 120) { 210 }, 160, 120)
        assertEquals(listOf(0, 90, 270, 180), plan.angles)
        assertEquals(listOf(OcrPass(true, OcrInk.COLOR), OcrPass(false, OcrInk.COLOR)),
            plan.passes(canReduce = true, filters = false))
        assertEquals(listOf(OcrPass(false, OcrInk.COLOR)), plan.passes(canReduce = false, filters = false))
    }

    @Test fun sessionHintOnlyBreaksSidewaysTiesAndThinRollsKeepResolution() {
        val rotated = ocrPlan(page(240, 160, true), 240, 160)
        assertEquals(listOf(270, 90, 0, 180), rotated.prefer(270).angles)
        assertSame(rotated, rotated.prefer(0))
        val upright = ocrPlan(page(240, 160, false), 240, 160)
        assertSame(upright, upright.prefer(270))
        assertEquals(listOf(180, 0, 90, 270), upright.prefer(180).angles)
        assertTrue(quickOcrFits(860, 1700))
        assertFalse(quickOcrFits(320, 1700))
        assertFalse(quickOcrFits(1700, 320))
        assertFalse(quickOcrFits(600, 1100))
    }

    @Test fun wordBoxesUseBothScaleFactorsIncludingRounding() {
        val amount = CriticalRegion("13.50", 350, 720, 550, 744)
        assertSame(amount, amount.scaled(1.0, 1.0))
        assertEquals(CriticalRegion("13.50", 496, 1020, 780, 1054),
            amount.scaled(851.0 / 600, 1700.0 / 1200))
    }
}
