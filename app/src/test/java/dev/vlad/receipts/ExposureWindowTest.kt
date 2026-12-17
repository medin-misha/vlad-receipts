package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureWindowTest {
    private val exposure = ExposureWindow()
    private val box = Paper(40, 10, 80, 110)
    private val width = 120
    private val gray = IntArray(width * 120)

    private fun sample(paper: Int, background: Int = 60, focused: Boolean = true): Boolean {
        gray.fill(background)
        for (y in box.top until box.bottom) for (x in box.left until box.right) {
            gray[y * width + x] = when {
                y % 13 < 4 && x % 7 < 3 -> 40
                y % 17 == 0 -> 255
                else -> paper
            }
        }
        return exposure.stable(gray, width, box, focused)
    }

    @Test fun smallVariationsAndChangingBackgroundAreStableAfterThreeSamples() {
        assertFalse(sample(220, 0))
        assertFalse(sample(216, 255))
        assertTrue(sample(224, 120))
        exposure.reset()
        assertFalse(sample(220))
        assertFalse(sample(220))
        assertTrue(sample(220))
    }

    @Test fun flickerNeedsRepeatedModerateCyclesAndExplicitApproval() {
        fun pulse(value: Int, allow: Boolean = true): Boolean {
            gray.fill(value)
            return exposure.stable(gray, width, box, allowFlicker = allow)
        }
        for (level in listOf(220, 207, 220, 207, 220)) assertFalse(pulse(level, false))
        assertTrue(pulse(207))
        exposure.reset()
        for (level in listOf(185, 190, 195, 200, 205, 210, 235, 210, 235, 210, 235))
            assertFalse(pulse(level))
        exposure.reset()
        for (level in listOf(240, 252, 240, 252, 240, 252)) assertFalse(pulse(level))
        exposure.reset()
        for (level in listOf(220, 207, 220, 207)) assertFalse(pulse(level))
        assertTrue(pulse(220))
    }

    @Test fun slowDriftAndSuddenChangesDelayCaptureUntilExposureSettles() {
        assertFalse(sample(170))
        assertFalse(sample(176))
        assertFalse(sample(182))
        assertFalse(sample(188))
        assertTrue(sample(189))
        assertFalse(sample(225))
        assertFalse(sample(225))
        assertTrue(sample(225))
    }

    @Test fun onlyAConvergedWindowDuringFocusCanContributeOneReading() {
        repeat(5) { assertFalse(sample(218, focused = false)) }
        assertFalse(sample(219))
        assertTrue(sample(220))
        exposure.reset()
        repeat(2) { assertFalse(sample(218, focused = false)) }
        assertFalse(sample(219))
        assertFalse(sample(220))
        assertTrue(sample(221))
    }

    @Test fun changedLightDuringFocusRequiresThreeFreshReadings() {
        repeat(3) { assertFalse(sample(218, focused = false)) }
        assertFalse(sample(235))
        assertFalse(sample(233))
        assertTrue(sample(231))
        assertTrue(exposure.lockable)
        sample(123)
        assertFalse(exposure.lockable)
        sample(249)
        assertFalse(exposure.lockable)
        gray.fill(220)
        for (y in 24..44) for (x in box.left until box.right) gray[y * width + x] = 255
        exposure.stable(gray, width, box)
        assertFalse(exposure.lockable)
    }
}
