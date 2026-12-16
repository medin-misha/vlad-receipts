package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class AutoPhotoTest {
    private val w = 360
    private val h = 480
    private val detector = ReceiptDetector()

    private fun image(
        left: Int = 75, top: Int = 36, paper: Int = 225, background: Int = 65,
        print: Boolean = true, tilt: Int = 0
    ) = IntArray(w * h) {
        val x = it % w - left - (it / w - h / 2) * tilt / 100
        val y = it / w - top
        when {
            x !in 0..209 || y !in 0..407 -> background
            print && y in 25..385 && y % 25 < 9 && x % 7 in 1..3 &&
                (x in 17..100 || x in 150..190) -> 38
            else -> paper
        }
    }

    @Test fun recognizesPaperWithPrintAcrossExposuresAndOrientations() {
        for (frame in listOf(image(), image(tilt = 7), image(paper = 162), image(background = 220))) {
            assertNotNull(detector.find(frame, w, h))
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            assertNotNull(detector.find(rotated, h, w))
        }
    }

    @Test fun ignoresClippedPaperAndEmptyOrLowContrastFrames() {
        for (frame in listOf(
            image(left = -12), image(top = -22), image(print = false), image(background = 225),
            image(paper = 92), IntArray(w * h) { 210 }, IntArray(w * h) { (it % 29) * 7 }
        )) {
            assertNull(detector.find(frame, w, h))
        }
    }

    @Test fun longNarrowRollWithWeakContrastTriggersInEitherOrientation() {
        val roll = IntArray(w * h) {
            val x = it % w - 164
            val y = it / w
            when {
                x !in 0..31 || y !in 35..444 -> 218
                y % 15 < 5 && x in 3..28 && x % 4 == 1 -> 40
                else -> 225
            }
        }
        assertNotNull(detector.find(roll, w, h))
        val rotated = IntArray(roll.size) { roll[(h - 1 - it % h) * w + it / h] }
        assertNotNull(detector.find(rotated, h, w))
    }

    @Test fun textWithoutContourCanTriggerOcrAndPreventsDuplicates() {
        val frame = image(background = 225)
        assertNull(detector.find(frame, w, h))
        assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
        val waiting = AutoShutter(PreviewSample(frame, w))
        for (t in 0L..3000L step 150L) assertEquals(State.WAITING, feed(waiting, frame, t))
        val empty = IntArray(w * h) { 225 }
        assertEquals(State.SEARCHING, feed(AutoShutter(), empty, 0))
        assertEquals(State.SEARCHING, feed(waiting, empty, 3150))
        assertEquals(State.REMOVED, feed(waiting, empty, 3300))
    }

    private fun feed(gate: AutoShutter, frame: IntArray, time: Long): State {
        return gate.update(frame, w, h, detector.observe(frame, w, h), time)
    }

    private fun capture(gate: AutoShutter, frame: IntArray, start: Long): State {
        assertEquals(State.STEADY, feed(gate, frame, start))
        assertEquals(State.FOCUSING, feed(gate, frame, start + 150))
        requireNotNull(gate.focus).result = FocusResult.SUCCESS
        assertEquals(State.EXPOSURE, feed(gate, frame, start + 300))
        assertEquals(State.EXPOSURE, feed(gate, frame, start + 450))
        return feed(gate, frame, start + 600)
    }

    @Test fun earlyFocusOverlapsStabilityButCannotShortenIt() {
        val gate = AutoShutter()
        val frame = image()
        assertEquals(State.STEADY, feed(gate, frame, 0))
        assertNull(gate.focus)
        assertEquals(State.FOCUSING, feed(gate, frame, 150))
        val request = requireNotNull(gate.focus)
        assertEquals(FocusPass.TEXT, request.pass)
        request.result = FocusResult.SUCCESS
        for (t in listOf(230L, 310L, 390L)) {
            assertEquals(State.EXPOSURE, feed(gate, frame, t))
            assertNull(gate.captured)
        }
        assertEquals(State.CAPTURE, feed(gate, frame, 470))
        assertSame(request, gate.focus)
    }

    @Test fun movementAfterEarlyLockRequiresFreshFocusAndExposure() {
        val gate = AutoShutter()
        val frame = image()
        feed(gate, frame, 0)
        feed(gate, frame, 150)
        val original = requireNotNull(gate.focus)
        original.result = FocusResult.SUCCESS
        for (t in listOf(230L, 310L)) assertEquals(State.EXPOSURE, feed(gate, frame, t))
        val shifted = image(left = 45)
        assertEquals(State.STEADY, feed(gate, shifted, 390))
        assertNull(gate.focus)
        assertEquals(State.FOCUSING, feed(gate, shifted, 540))
        val next = requireNotNull(gate.focus)
        assertNotSame(original, next)
        assertEquals(State.FOCUSING, feed(gate, shifted, 840))
        next.result = FocusResult.SUCCESS
        assertEquals(State.EXPOSURE, feed(gate, shifted, 920))
        assertEquals(State.EXPOSURE, feed(gate, shifted, 1000))
        assertEquals(State.CAPTURE, feed(gate, shifted, 1080))
    }

    @Test fun onlyStableFocusedFramesCanTriggerOnce() {
        val gate = AutoShutter()
        val sheet = image()
        assertEquals(State.CAPTURE, capture(gate, sheet, 0))
        for (t in 1050L..2100L step 150L) assertEquals(State.WAITING, feed(gate, sheet, t))
    }

    @Test fun movingSheetMustSettleEvenWhenPrintIsAlreadyVisible() {
        for (previous in listOf(null, PreviewSample(image(left = 120), w))) {
            val gate = AutoShutter(previous)
            assertEquals(State.SEARCHING, feed(gate, image(left = -30), 0))
            assertEquals(State.SEARCHING, feed(gate, image(left = -5), 150))
            assertEquals(State.STEADY, feed(gate, image(left = 24, tilt = 6), 300))
            assertEquals(State.CAPTURE, capture(gate, image(left = 70), 450))
        }
    }

    @Test fun motionlessBlankSheetCannotTriggerTheShutter() {
        val gate = AutoShutter()
        val blank = image(print = false)
        for (t in 0L..3000L step 200L) assertNotEquals(State.CAPTURE, feed(gate, blank, t))
        assertEquals(State.CAPTURE, capture(gate, image(), 3200))
    }

    @Test fun emptyTableDoesNotShowAFramingErrorOrStartLensHunting() {
        val gate = AutoShutter()
        val empty = IntArray(w * h) { 65 }
        for (t in 0L..2800L step 200) assertEquals(State.SEARCHING, feed(gate, empty, t))
        assertNull(gate.focus)
        assertEquals(State.CAPTURE, capture(gate, image(), 3000))
    }

    @Test fun onlyClippedPaperAsksForMoreSpaceAndCannotFire() {
        val gate = AutoShutter()
        val cut = image(top = -20)
        for (t in 0L..1050L step 150) assertNotEquals(State.CAPTURE, feed(gate, cut, t))
        assertEquals(FocusPass.SEARCH, gate.focus?.pass)
        assertEquals(State.REPOSITION, feed(gate, cut, 1200))
        assertNull(gate.captured)
        assertEquals(State.CAPTURE, capture(gate, image(), 1350))
    }

    @Test fun largeCloseUpWithOneStripOfTableDoesNotPassAsWholeReceipt() {
        val frame = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                x < 145 -> 61
                y % 25 < 9 && x in 175..300 && x % 7 in 1..3 -> 54
                else -> 191
            }
        }
        assertTrue(detector.observe(frame, w, h).clipped)
        assertTrue(detector.section(frame, w, h).printed)
    }

    @Test fun shortPaperAboveABrightTableEdgeUsesPrintForFocus() {
        val frame = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                y >= 385 -> 185
                x !in 90..265 || y !in 104..295 -> 52
                y % 18 < 7 && x in 110..243 && x % 7 in 1..3 -> 78
                else -> 189
            }
        }
        val first = AutoShutter()
        assertEquals(State.CAPTURE, capture(first, frame, 0))
        val target = requireNotNull(first.focus).target
        assertTrue(target.y * h in 104f..295f)
        val retry = AutoShutter(avoid = target)
        assertEquals(State.CAPTURE, capture(retry, frame, 0))
        assertNotEquals(target, retry.focus?.target)
    }

    @Test fun lensKeepsSearchingForUnreadablePrintEvenOnTheNextReceipt() {
        val soft = image(left = 45, paper = 174, print = false)
        for (gate in listOf(AutoShutter(), AutoShutter(PreviewSample(image(), w)))) {
            for (t in 0L..450L step 150) feed(gate, soft, t)
            val first = requireNotNull(gate.focus)
            assertEquals(FocusPass.SEARCH, first.pass)
            first.result = FocusResult.SUCCESS
            for (t in 600L..2400L step 150) {
                assertEquals(State.FOCUSING, feed(gate, soft, t))
                assertSame(first, gate.focus)
            }
            assertEquals(State.FOCUSING, feed(gate, soft, 2550))
            assertNotSame(first, gate.focus)
            assertNotEquals(first.target, gate.focus!!.target)
            assertNull(gate.captured)
            assertEquals(State.CAPTURE, capture(gate, image(left = 45, paper = 174), 2700))
        }
    }

    @Test fun lowContrastWithoutReadableEdgesMetersTheCenterButNeverShoots() {
        val gate = AutoShutter()
        val frame = IntArray(w * h) { 75 + (it % w) / 8 }
        val unseen = ReceiptDetector.Observation(null, false, false)
        for (t in 0L..900L step 150) {
            assertNotEquals(State.CAPTURE, gate.update(frame, w, h, unseen, t))
            gate.focus?.result = FocusResult.SUCCESS
        }
        assertEquals(FocusTarget(.5f, .5f), gate.focus?.target)
        assertEquals(State.CAPTURE, capture(gate, image(), 1050))
    }

    @Test fun blurredPrintCanComeIntoFocusWithoutRepositioning() {
        val gate = AutoShutter()
        val sharp = image()
        val blurred = IntArray(sharp.size) { i ->
            if (i % w !in 5 until w - 5) sharp[i]
            else (i - 5..i + 5).sumOf { sharp[it] } / 11
        }
        assertEquals(State.SEARCHING, feed(gate, blurred, 0))
        assertTrue(detector.paperVisible)
        assertEquals(State.CAPTURE, capture(gate, sharp, 150))
    }

    @Test fun afterConfirmationNewPrintTriggersWithoutAnyEmptyFrame() {
        val first = AutoShutter()
        val original = image()
        assertEquals(State.CAPTURE, capture(first, original, 0))
        val next = AutoShutter(requireNotNull(first.captured))
        for (t in 3000L..6000L step 500L) assertEquals(State.WAITING, feed(next, original, t))
        val changed = original.copyOf()
        for (y in 90..115) for (x in 98..186) changed[y * w + x] = if (x % 8 < 4) 35 else 225
        assertEquals(State.CAPTURE, capture(next, changed, 6200))
    }

    @Test fun brightBackgroundAndSlowFramesCannotPermanentlyLockTheCamera() {
        val first = AutoShutter()
        assertEquals(State.CAPTURE, capture(first, image(), 0))
        val next = AutoShutter(requireNotNull(first.captured))
        val table = image(print = false)
        for (t in 3000L..8000L step 1000L) {
            assertEquals(State.SEARCHING, feed(next, table, t))
            assertTrue(detector.paperVisible)
        }
        assertEquals(State.CAPTURE, capture(next, image(left = 110), 9000))
    }

    @Test fun nextSheetCannotFireDuringMovementClippingOrLossOfFocus() {
        val gate = AutoShutter(PreviewSample(image(), w))
        for ((i, frame) in listOf(image(), image(left = 104), image(top = -20),
            image(print = false), image(paper = 162), image(print = false, tilt = 7)).withIndex()) {
            for (j in 0..5) {
                val time = (6L * i + j) * 200
                val current = if (i == 1) image(left = if (j % 2 == 0) 48 else 102) else frame
                assertNotEquals(State.CAPTURE, feed(gate, current, time))
                gate.focus?.result = FocusResult.SUCCESS
            }
        }
    }

    @Test fun singleMissingFrameAndCameraPauseDoNotUnlockSavedReceipt() {
        val gate = AutoShutter(PreviewSample(image(), w))
        val empty = IntArray(w * h) { 70 }
        assertEquals(State.SEARCHING, feed(gate, empty, 0))
        assertEquals(State.WAITING, feed(gate, image(), 150))
        assertEquals(State.SEARCHING, feed(gate, empty, 300))
        assertEquals(State.SEARCHING, feed(gate, empty, 3000))
        assertEquals(State.REMOVED, feed(gate, empty, 3150))
    }

    @Test fun batchCapturesOncePerSheetEvenWhenReplacementLooksIdentical() {
        val sheet = image()
        val empty = IntArray(w * h) { 65 }
        var gate = AutoShutter()
        var shots = 0
        var time = 0L
        repeat(3) { index ->
            repeat(15) {
                time += 150
                val state = feed(gate, sheet, time)
                if (state == State.FOCUSING) gate.focus?.result = FocusResult.UNSUPPORTED
                if (state == State.CAPTURE) {
                    shots++
                    gate = AutoShutter(requireNotNull(gate.captured))
                }
            }
            assertEquals(index + 1, shots)
            assertEquals(State.SEARCHING, feed(gate, empty, time + 150))
            assertEquals(State.REMOVED, feed(gate, empty, time + 300))
            gate = AutoShutter()
            time += 300
            repeat(24) {
                time += 150
                assertEquals(State.SEARCHING, feed(gate, empty, time))
            }
        }
    }

    @Test fun readsOnlyVisibleLuminanceWithPaddingAndPixelStride() {
        val plane = ByteBuffer.allocate(100)
        plane.position(3)
        plane.put(21, 255.toByte()).put(25, 16).put(53, 98).put(57, 0)
        val data = IntArray(4)
        readLuma(plane, 16, 2, 1, 1, 2, 2, 2, data)
        assertArrayEquals(intArrayOf(255, 16, 98, 0), data)
        assertEquals(3, plane.position())
    }

    @Test fun staleFocusAndCallbacksFromAnotherSheetCannotArmCapture() {
        val gate = AutoShutter()
        for (t in 0L..450L step 150L) feed(gate, image(), t)
        val old = requireNotNull(gate.focus)
        assertEquals(State.STEADY, feed(gate, image(left = 45), 600))
        old.result = FocusResult.SUCCESS
        for (t in 750L..1050L step 150L) feed(gate, image(left = 45), t)
        assertNotSame(old, gate.focus)
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1200))
        val missed = requireNotNull(gate.focus)
        missed.result = FocusResult.FAILED
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1350))
        val retry = requireNotNull(gate.focus)
        assertEquals(FocusPass.RETRY, retry.pass)
        assertNotEquals(missed.target, retry.target)
        missed.result = FocusResult.SUCCESS
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1500))
        assertNull(gate.captured)
        retry.result = FocusResult.SUCCESS
        for (t in 1650L..1800L step 150) assertEquals(State.EXPOSURE, feed(gate, image(left = 45), t))
        assertEquals(State.CAPTURE, feed(gate, image(left = 45), 1950))
    }

    @Test fun missingOrNegativeFocusCallbacksRecoverWithoutTouch() {
        val frame = image()
        for (failure in listOf(null, FocusResult.FAILED)) {
            val gate = AutoShutter()
            val passes = mutableListOf<FocusPass>()
            val states = mutableListOf<State>()
            for (i in 0..40) {
                states.add(feed(gate, frame, i * 150L))
                gate.focus?.let { request ->
                    if (passes.lastOrNull() != request.pass) passes.add(request.pass)
                    if (request.pass != FocusPass.CONTINUOUS) request.result = failure
                }
            }
            assertEquals(listOf(FocusPass.TEXT, FocusPass.RETRY, FocusPass.CONTINUOUS), passes)
            assertEquals(1, states.count { it == State.CAPTURE })
            assertEquals(2, states.count { it == State.EXPOSURE })
        }
    }

    @Test fun motionDuringContinuousFocusCancelsCapture() {
        val gate = AutoShutter()
        for (t in 0L..750L step 150) {
            feed(gate, image(), t)
            gate.focus?.result = FocusResult.FAILED
        }
        assertEquals(FocusPass.CONTINUOUS, gate.focus?.pass)
        assertEquals(State.STEADY, feed(gate, image(left = 50), 900))
        assertNull(gate.focus)
        assertNull(gate.captured)
        assertEquals(State.CAPTURE, capture(gate, image(left = 35), 1050))
    }

    @Test fun stableLightIsRequiredAfterMetering() {
        val gate = AutoShutter()
        for (t in 0L..450L step 150L) feed(gate, image(), t)
        gate.focus!!.result = FocusResult.UNSUPPORTED
        for (i in 0..8) assertNotEquals(State.CAPTURE,
            feed(gate, image(paper = if (i % 2 == 0) 220 else 208), 600L + 150L * i))
        assertEquals(State.EXPOSURE, feed(gate, image(paper = 220), 1950))
        assertEquals(State.CAPTURE, feed(gate, image(paper = 220), 2100))
    }

    @Test fun focusesOnPrintAndRotatesCoordinates() {
        val p = FocusTarget.locate(image(), w, h, ReceiptDetector.Paper(75, 36, 285, 444))
        assertTrue(p.x * w in 90f..177f || p.x * w in 223f..267f)
        assertEquals(FocusTarget(1f - p.y, p.x), p.rotated(90))
        assertEquals(FocusTarget(1f - p.x, 1f - p.y), p.rotated(180))
        assertEquals(FocusTarget(p.y, 1f - p.x), p.rotated(270))
    }
}
