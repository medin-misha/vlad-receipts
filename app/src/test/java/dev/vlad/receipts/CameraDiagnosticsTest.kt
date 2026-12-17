package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class CameraDiagnosticsTest {
    private val trace = CameraTrace()
    private val shutter = AutoShutter()
    private val viewport = PreviewViewport(120, 180, 0)
    private val printed = Observation(Paper(16, 10, 104, 170), true, true)
    private val pixels = IntArray(120 * 180) {
        if (it % 120 % 7 < 3 && it / 120 % 15 < 5) 42 else 210
    }

    private fun feed(now: Long, seen: Observation = printed, cut: Paper? = null,
                     gray: IntArray = pixels): CameraDiagnostics? {
        val old = shutter.focus
        val status = shutter.update(gray, 120, 180, seen, now)
        return trace.sample(now, viewport, seen, cut, status, shutter, LensReading.UNKNOWN,
            old !== shutter.focus)
    }

    @Test fun normalizedCropMatchesAllRotationsAndCenterFill() {
        val point = viewport.corner(30, 60)
        fun check(rotation: Int, x: Float, y: Float) {
            val sideways = rotation % 180 != 0
            val result = viewport.copy(rotation = rotation).map(point,
                if (sideways) 360f else 240f, if (sideways) 240f else 360f)
            assertEquals(x, result.x, .001f)
            assertEquals(y, result.y, .001f)
        }
        check(0, 60f, 120f)
        check(90, 240f, 60f)
        check(180, 180f, 240f)
        check(270, 120f, 180f)
        val square = viewport.map(point, 240f, 240f)
        assertEquals(60f, square.x, .001f)
        assertEquals(60f, square.y, .001f)
    }

    @Test fun cutIsDrawnInsteadOfMeteringHintAndFullFrameHasNoFakeBorder() {
        val cut = Paper(0, 10, 110, 150)
        val clipped = feed(0, printed.copy(printed = false, clipped = true), cut)!!
        assertEquals(Detection.CLIPPED, clipped.detection)
        assertEquals(cut, clipped.box)
        val full = feed(60, printed.copy(box = Paper(0, 0, 120, 180)))!!
        assertEquals(Detection.FULL_FRAME, full.detection)
        assertNull(full.box)
        val blank = feed(120, Observation(null, false, false))!!
        assertNull(blank.box)
        assertNull(blank.target)
        assertEquals(Detection.NONE, blank.detection)
    }

    @Test fun stableStageRefreshesAndTraceKeepsLastFourTransitions() {
        assertEquals(State.STEADY, feed(0)!!.history.single())
        val focus = feed(60)!!
        assertEquals(1, focus.focusSteps)
        assertEquals(shutter.focus!!.target, focus.target)
        assertNull(feed(120))
        assertEquals(120L, feed(180)!!.elapsedMs)
        shutter.focus!!.result = FocusResult.SUCCESS
        assertEquals(AutoShutter.Wait.LIGHT, feed(240)!!.wait)
        val moved = feed(300, printed.copy(box = Paper(2, 10, 90, 170)))!!
        assertEquals(FocusReset.OUTLINE, moved.lastReset)
        assertNull(moved.target)
        val next = feed(360, printed.copy(box = Paper(2, 10, 90, 170)))!!
        assertEquals(FocusReset.OUTLINE, next.lastReset)
        assertEquals(2, next.focusSteps)
        assertEquals(listOf(State.FOCUSING, State.EXPOSURE, State.STEADY, State.FOCUSING), next.history)
    }

    @Test fun waitingForStillnessIsDistinctFromWaitingForLight() {
        feed(0)
        feed(60)
        shutter.focus!!.result = FocusResult.SUCCESS
        assertEquals(AutoShutter.Wait.LIGHT, feed(120)!!.wait)
        feed(180)
        assertEquals(AutoShutter.Wait.SETTLING, feed(240)!!.wait)
        assertEquals(State.CAPTURE, feed(480)!!.history.last())
    }

    @Test fun losingPrintAndLongFrameGapsHaveDistinctCauses() {
        feed(0)
        feed(60)
        assertEquals(FocusReset.PRINT_LOST, feed(120, printed.copy(printed = false))!!.lastReset)
        feed(180)
        feed(240)
        assertEquals(FocusReset.GAP, feed(720)!!.lastReset)
    }
}
