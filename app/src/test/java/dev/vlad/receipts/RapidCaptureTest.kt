package dev.vlad.receipts

import android.hardware.camera2.CaptureResult
import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class RapidCaptureTest {
    private val w = 120
    private val h = 160
    private val paper = Paper(30, 10, 90, 150)
    private val seen = Observation(paper, true, true)
    private val print = IntArray(w * h) {
        val x = it % w
        val y = it / w
        when {
            x !in 30..89 || y !in 10..149 -> 65
            x in 38..80 && y in 25..130 && x % 7 < 3 && y % 15 < 5 -> 40
            else -> 220
        }
    }

    private fun lens(t: Long, af: Int = CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED,
                     moving: Boolean = false) =
        LensReading((t + 1) * 1_000_000, t, af, moving, 3f)

    private fun AutoShutter.feed(t: Long, reading: LensReading = lens(t), gray: IntArray = print) =
        update(gray, w, h, seen, t, reading)

    private fun reused(): AutoShutter {
        val gate = AutoShutter()
        assertEquals(State.STEADY, gate.feed(0))
        assertEquals(State.FOCUSING, gate.feed(60))
        val req = requireNotNull(gate.focus)
        assertNotNull(req.frame)
        req.reused = true
        req.result = FocusResult.SUCCESS
        return gate
    }

    @Test fun rapidWindowNeedsFreshLensEvidenceAndThreeStableLightSamples() {
        val gate = reused()
        // Stability is satisfied at 180 ms, but the third fresh exposure arrives at 240 ms.
        for (t in 120L..180L step 60) assertEquals(State.EXPOSURE, gate.feed(t))
        assertEquals(State.CAPTURE, gate.feed(240))
        assertNotNull(gate.focus?.measured)

        val unknown = reused()
        for (t in 120L..240L step 60) assertEquals(State.EXPOSURE, unknown.feed(t, LensReading.UNKNOWN))
        assertEquals(State.CAPTURE, unknown.feed(300, LensReading.UNKNOWN))
    }

    @Test fun tripodWithBothPhysicalLocksUsesThreeSamplesBy180ms() {
        val fixed = FixedLight(object : FixedLight.Driver {
            override fun freeze(color: Boolean, done: (Boolean) -> Unit): Boolean {
                done(true)
                return true
            }
            override fun restore() = Unit
        }) { it.run() }
        val light = ExposureWindow()
        repeat(3) { light.stable(print, w, paper) }
        val locked = CaptureResult.CONTROL_AE_STATE_LOCKED
        assertFalse(fixed.ready(light, true, 0, CaptureResult.CONTROL_AE_STATE_CONVERGED))
        assertTrue(fixed.ready(light, true, 60, locked))
        for (middle in listOf(lens(120).copy(ae = locked), lens(120), lens(60).copy(ae = locked))) {
            val gate = AutoShutter(fixedLight = fixed)
            gate.feed(0)
            gate.feed(60, lens(60).copy(ae = locked))
            requireNotNull(gate.focus).apply {
                reused = true
                result = FocusResult.SUCCESS
            }
            assertEquals(State.EXPOSURE, gate.feed(120, middle))
            val at180 = gate.feed(180, lens(180).copy(ae = locked))
            if (middle.exposureLocked && middle.receivedMs == 120L) assertEquals(State.CAPTURE, at180) else {
                assertEquals(State.EXPOSURE, at180)
                assertEquals(State.CAPTURE, gate.feed(240, lens(240).copy(ae = locked)))
            }
        }
    }

    @Test fun handTremorKeepsTheOriginalFocusUntilCapture() {
        val gate = AutoShutter()
        val shifted = IntArray(print.size) { print[(it + 1) % print.size] }
        assertEquals(State.STEADY, gate.feed(0))
        assertEquals(State.FOCUSING, gate.feed(60, gray = shifted))
        val request = requireNotNull(gate.focus)
        request.result = FocusResult.SUCCESS
        assertEquals(State.EXPOSURE, gate.feed(120))
        assertEquals(State.EXPOSURE, gate.feed(180, gray = shifted))
        assertEquals(State.EXPOSURE, gate.feed(240))
        assertEquals(State.CAPTURE, gate.feed(300, gray = shifted))
        assertSame(request, gate.focus)
    }

    @Test fun staleLockChangedDistanceAndMovementCannotPassFastPath() {
        val gate = reused()
        for (t in 120L..180L step 60) gate.feed(t)
        assertEquals(State.FOCUSING, gate.feed(240, lens(240).copy(distance = 4f)))
        assertEquals(FocusPass.RETRY, gate.focus?.pass)
        assertNull(gate.captured)
        val moving = reused()
        assertEquals(State.FOCUSING, moving.feed(120, lens(120, moving = true)))
        assertEquals(FocusPass.RETRY, moving.focus?.pass)
        val stale = lens(200)
        assertTrue(stale.currentFor(stale.timestamp, 230))
        assertFalse(stale.currentFor(stale.timestamp - 1, 230))
        assertFalse(stale.currentFor(stale.timestamp, 500))
        assertFalse(stale.currentFor(stale.timestamp + 200_000_000, 205))
    }

    @Test fun contradictoryMovingFlagNeedsConsistentIndependentDistanceSamples() {
        val history = ArrayDeque((0L..150L step 50L).map { lens(it, moving = true) })
        val last = history.last()
        assertTrue(last.hasStableDistance(history))
        assertFalse(last.copy(distance = null).hasStableDistance(history))
        assertFalse(last.copy(af = CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN).hasStableDistance(history))
        assertFalse(history[2].hasStableDistance(history))
        history[1] = history[1].copy(distance = 2.8f)
        assertFalse(last.hasStableDistance(history))
        history[1] = history[0]
        assertFalse(last.hasStableDistance(history))
    }

    @Test fun missingCallbackNeedsANewCycleAndTwoDifferentSharpLockedFrames() {
        val gate = AutoShutter()
        gate.feed(0)
        gate.feed(60)
        val req = requireNotNull(gate.focus)
        req.dispatched = 60
        for (t in 120L..300L step 60) gate.feed(t)
        assertFalse(req.metadataConfirmed)
        assertEquals(State.FOCUSING, gate.feed(360, lens(360, CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, true)))
        assertEquals(State.FOCUSING, gate.feed(420))
        assertEquals(State.FOCUSING, gate.feed(480, lens(420)))
        assertFalse(req.metadataConfirmed)
        assertEquals(State.EXPOSURE, gate.feed(540))
        assertTrue(req.metadataConfirmed)
        assertEquals(State.CAPTURE, gate.feed(600))
    }

    @Test fun onlyFreshNegativeLensResultsVetoAnEarlierSuccess() {
        val gate = AutoShutter()
        gate.feed(0)
        gate.feed(60)
        val request = requireNotNull(gate.focus)
        request.dispatched = 60
        request.result = FocusResult.SUCCESS
        val failed = CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
        assertEquals(State.EXPOSURE, gate.feed(120, lens(50, failed)))
        for (t in 180L..240L step 60) gate.feed(t)
        assertSame(request, gate.focus)
        assertEquals(State.FOCUSING, gate.feed(300, lens(300, failed)))
        assertEquals(FocusPass.RETRY, gate.focus?.pass)
        assertNull(gate.captured)
    }

    @Test fun apparentLensSweepContinuesTheRequestButRestartsStability() {
        val blurred = IntArray(print.size) { i ->
            if (i % w !in 2 until w - 2 || i / w !in 2 until h - 2) print[i]
            else (-2..2).sumOf { y -> (-2..2).sumOf { x -> print[i + y * w + x] } } / 25
        }
        val gate = AutoShutter()
        gate.feed(0)
        gate.feed(60)
        val request = requireNotNull(gate.focus)
        assertEquals(State.FOCUSING, gate.feed(120, gray = blurred))
        assertEquals(State.FOCUSING, gate.feed(180))
        assertSame(request, gate.focus)
        request.result = FocusResult.SUCCESS
        for (t in 240L..420L step 60) assertNotEquals(State.CAPTURE, gate.feed(t))
        assertEquals(State.CAPTURE, gate.feed(480))
    }

    @Test fun droppedSingleRowStartsNewCaptureBeforeBannerExpires() {
        val before = print.copyOf()
        for (y in 90..94) for (x in 38..80) before[y * w + x] = 220
        val gate = AutoShutter(PreviewSample(print, w, paper))
        assertEquals(State.WAITING, gate.feed(0))
        assertEquals(State.STEADY, gate.feed(150, gray = before))
        assertEquals(State.FOCUSING, gate.feed(210, gray = before))
        gate.focus!!.result = FocusResult.SUCCESS
        for (t in 270L..390L step 60) assertNotEquals(State.CAPTURE, gate.feed(t, gray = before))
        assertEquals(State.CAPTURE, gate.feed(450, gray = before))
    }

    @Test fun failedFirstRequestDoesNotCountAsAPhoto() {
        val timing = CaptureClock()
        timing.requested(110, true, true)
        timing.received(210, false)
        timing.received(310, true)
        timing.reading(350)
        timing.saving(410)
        val result = timing.finish(500)
        assertEquals(1, result.photos)
        assertEquals(200L, result.burst)
        assertEquals(40L, result.selection)
    }

    @Test fun elapsedTimesStartAtNewPaperAndAvoidDoubleCountingThePair() {
        val timing = CaptureClock()
        timing.preview(10, State.SEARCHING, true, false)
        timing.preview(100, State.WAITING, true, false)
        timing.preview(300, State.STEADY, true, false)
        timing.preview(360, State.FOCUSING, true, true)
        timing.preview(480, State.EXPOSURE, true, false)
        timing.preview(600, State.CAPTURE, true, false)
        timing.requested(610, true, true)
        timing.started(655)
        timing.received(750, true)
        timing.started(801)
        timing.received(930, true)
        timing.reading(960)
        timing.saving(1220)
        assertEquals(CaptureTimings(60, 120, 130, 310, 355, 320, 30, 260, 100, 1020,
            1, true, true, 2), timing.finish(1320))
    }

    @Test fun failedSecondLockIsCaptureTimeEvenWhenNoSecondPhotoArrives() {
        val timing = CaptureClock()
        timing.requested(100, false, false)
        timing.received(260, true)
        timing.refocused(270, 2770)
        timing.reading(2800)
        timing.saving(2900)
        val result = timing.finish(3000)
        assertEquals(1, result.photos)
        assertEquals(2500L, result.refocusing)
        assertEquals(2670L, result.burst)
        assertEquals(30L, result.selection)
    }

    @Test fun refocusingAccumulatesInsideTheBurstWithoutCountingTheExposures() {
        val timing = CaptureClock()
        timing.requested(100, false, false)
        timing.received(200, true)
        timing.refocused(210, 260)
        timing.received(350, true)
        timing.refocused(365, 435)
        timing.received(550, true)
        timing.reading(620)
        timing.saving(710)
        val result = timing.finish(810)
        assertEquals(120L, result.refocusing)
        assertEquals(450L, result.burst)
        assertEquals(70L, result.selection)
    }
}
