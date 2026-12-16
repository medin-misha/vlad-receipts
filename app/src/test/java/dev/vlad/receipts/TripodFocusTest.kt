package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class TripodFocusTest {
    private val focus = TripodFocus()
    private val sheet = Paper(60, 20, 180, 300)

    private fun frame(
        box: Paper = sheet, offset: Int = 0, paper: Int = 210, ink: Int = 52,
        width: Int = 240, bars: Boolean = false
    ): TripodFrame? {
        val height = 320
        val gray = IntArray(width * height) {
            val x = it % width
            val y = it / width
            when {
                x !in box.left until box.right || y !in box.top until box.bottom -> 55
                x - box.left - offset in 15..48 && x % 7 < 3 && (bars || y % 17 < 6) -> ink
                else -> paper
            }
        }
        return TripodFrame.measure(gray, width, height, box)
    }

    private fun lock(distance: Float? = null) {
        focus.remember(requireNotNull(frame()), 90, 500, distance)
        focus.confirm()
    }

    @Test fun onlySuccessfulShotsAllowReuse() {
        val current = requireNotNull(frame())
        focus.confirm()
        assertFalse(focus.reuse(current, 90, 500))
        focus.remember(current, 90, 500)
        assertFalse(focus.reuse(current, 90, 600))
        focus.confirm()
        assertFalse(focus.reuse(current, 90, 700))
        lock()
        assertTrue(focus.reuse(current, 90, 800))
        assertFalse(focus.reuse(current, 90, 900))
    }

    @Test fun missingLensMetadataPreservesTheConservativeLimit() {
        lock()
        val shifted = frame(Paper(63, 23, 183, 303), offset = 50)
        assertTrue(focus.reuse(shifted, 90, 7_000))
        focus.confirm()
        assertTrue(focus.reuse(shifted, 90, 9_500))
        focus.confirm()
        assertFalse(focus.reuse(shifted, 90, 9_501))
        lock()
        assertFalse(focus.reuse(shifted, 90, 499))
    }

    @Test fun cameraConfirmedFocusCanLastForTheEntireBatch() {
        lock(3f)
        val shifted = frame(Paper(73, 24, 193, 304), offset = 50)
        assertTrue(focus.reuse(shifted, 90, 60_000, focused = true, moving = false, distance = 3.02f))
        focus.confirm()
        assertTrue(focus.reuse(frame(), 90, 180_000, focused = true))
        focus.confirm()
        assertTrue(focus.reuse(frame(), 90, 300_000, moving = false, distance = 2.98f))
        focus.confirm()
        assertFalse(focus.reuse(frame(), 90, 300_100, moving = false))
    }

    @Test fun lensContradictionsInvalidateEvenAFreshLock() {
        lock(3f)
        assertFalse(focus.reuse(frame(), 90, 550, focused = false, moving = false, distance = 3f))
        lock(3f)
        assertFalse(focus.reuse(frame(), 90, 550, focused = true, moving = true, distance = 3f))
        for (different in listOf(2.6f, 3.2f, Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            lock(3f)
            assertFalse(focus.reuse(frame(), 90, 550, focused = true, distance = different))
            focus.confirm()
            assertFalse(focus.reuse(frame(), 90, 600, focused = true, distance = 3f))
        }
    }

    @Test fun lensMetadataCannotOverrideAnUncertainPlaneOrProgressiveBlur() {
        for (different in listOf(
            frame(Paper(55, 20, 185, 300)), frame(Paper(90, 20, 210, 300)),
            frame(paper = 225), frame(width = 250), frame(bars = true)
        )) {
            lock(3f)
            assertFalse(focus.reuse(different, 90, 60_000, focused = true, moving = false, distance = 3f))
        }
        lock(3f)
        assertTrue(focus.reuse(frame(ink = 72), 90, 10_000, focused = true, distance = 3f))
        focus.confirm()
        // The second drop is small relative to the last frame, large relative to the lock.
        assertFalse(focus.reuse(frame(ink = 92), 90, 12_000, focused = true, distance = 3f))
    }

    @Test fun rotationAndResetInvalidateEvenAnOtherwisePerfectMatch() {
        lock()
        assertFalse(focus.reuse(frame(), 270, 600))
        focus.confirm()
        assertFalse(focus.reuse(frame(), 90, 601))
        lock()
        focus.reset()
        focus.confirm()
        assertFalse(focus.reuse(frame(), 90, 602))
    }

    @Test fun refocusAfterChangeInSizePositionLightOrStrokeSharpness() {
        for (different in listOf(
            frame(box = Paper(55, 20, 185, 300)), frame(box = Paper(60, 35, 180, 315)),
            frame(width = 250), frame(paper = 225), frame(ink = 110)
        )) {
            lock()
            assertFalse(focus.reuse(requireNotNull(different), 90, 600))
            assertFalse(focus.reuse(frame(), 90, 700))
        }
    }

    @Test fun uncertainEdgesAndOneDimensionalPrintCannotSkipMetering() {
        assertNull(frame(box = Paper(0, 0, 240, 320)))
        assertNull(frame(box = Paper(60, 0, 180, 270)))
        assertNull(frame(box = Paper(60, 20, 85, 300)))
        assertNull(frame(ink = 210))
        assertNull(frame(ink = 180))
        assertNull(frame(bars = true))
        lock()
        assertFalse(focus.reuse(null, 90, 700))
        focus.confirm()
        assertFalse(focus.reuse(frame(), 90, 800))
    }
}
