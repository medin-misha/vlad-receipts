package dev.vlad.receipts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilityWindowTest {
    private val window = StabilityWindow()

    @Test fun firstFrameStartsThe300msWindow() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(145, true))
        assertFalse(window.ready(299, true))
        assertTrue(window.ready(300, true))
    }

    @Test fun aSingleSlowPairCannotTriggerEvenAfter300ms() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(400, true))
        assertTrue(window.ready(460, true))
    }

    @Test fun motionRestartsTheClock() {
        assertFalse(window.ready(0, true))
        assertFalse(window.ready(300, true))
        assertFalse(window.ready(450, false))
        assertFalse(window.ready(600, true))
        assertFalse(window.ready(749, true))
        assertTrue(window.ready(750, true))
    }

    @Test fun onlyGapsOver400msInterruptStability() {
        assertFalse(window.ready(1000, true))
        assertFalse(window.ready(1150, true))
        assertFalse(window.ready(1551, true))
        assertFalse(window.ready(1701, true))
        assertTrue(window.ready(2101, true))
    }

    @Test fun resetRequiresFreshSamples() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(300, true))
        window.reset()
        assertFalse(window.ready(450, true))
    }

    @Test fun confirmedTripodNeeds180msOfDenseSamples() {
        assertFalse(window.ready(0, false))
        for (t in listOf(60L, 120L, 179L)) assertFalse(window.ready(t, true, tripod = true))
        assertTrue(window.ready(180, true, tripod = true))
        assertFalse(window.ready(240, true, tripod = false))
        assertTrue(window.ready(450, true))
    }

    @Test fun singlePairAt180msIsTooSparseEvenOnTripod() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(180, true, tripod = true))
        assertFalse(window.ready(270, true, tripod = true))
        assertTrue(window.ready(360, true, tripod = true))
    }

    @Test fun sparsePreviewUsesNormalWindowEvenOnTripod() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(300, true, tripod = true))
        assertTrue(window.ready(400, true, tripod = true))
    }

    @Test fun motionAndResetClearTripodProgress() {
        assertFalse(window.ready(0, false))
        assertFalse(window.ready(150, true, tripod = true))
        assertFalse(window.ready(300, false, tripod = true))
        assertFalse(window.ready(450, true, tripod = true))
        assertTrue(window.ready(600, true, tripod = true))
        window.reset()
        assertFalse(window.ready(650, true, tripod = true))
    }
}
