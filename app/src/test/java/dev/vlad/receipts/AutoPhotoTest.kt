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
        assertEquals(State.CAPTURE, feed(AutoShutter(), frame, 0))
        val waiting = AutoShutter(BatchStep.CONFIRMING)
        for (t in 0L..3000L step 150L) assertEquals(State.WAITING, feed(waiting, frame, t))
        val empty = IntArray(w * h) { 225 }
        assertEquals(State.SEARCHING, feed(AutoShutter(), empty, 0))
        assertEquals(State.WAITING, feed(waiting, empty, 3150))
        assertEquals(State.REMOVED, feed(waiting, empty, 3300))
    }

    private fun feed(gate: AutoShutter, frame: IntArray, time: Long): State {
        return detector.preview(frame, w, h, gate, time)
    }

    @Test fun firstReadableFrameTriggersOnlyOneCapture() {
        val gate = AutoShutter()
        val sheet = image()
        assertEquals(State.CAPTURE, feed(gate, sheet, 0))
        for (t in 150L..2100L step 150L) assertEquals(State.WAITING, feed(gate, sheet, t))
    }

    @Test fun movingSheetTriggersAsSoonAsAllEdgesAndPrintAreVisible() {
        for (step in listOf(BatchStep.FIRST, BatchStep.NEXT)) {
            val gate = AutoShutter(step)
            assertEquals(State.SEARCHING, feed(gate, image(left = -30), 0))
            assertEquals(State.SEARCHING, feed(gate, image(left = -5), 150))
            assertEquals(State.CAPTURE, feed(gate, image(left = 24, tilt = 6), 300))
            assertEquals(State.WAITING, feed(gate, image(left = 70), 450))
        }
    }

    @Test fun motionlessBlankSheetCannotTriggerTheShutter() {
        val gate = AutoShutter()
        val blank = image(print = false)
        for (t in 0L..3000L step 200L) assertNotEquals(State.CAPTURE, feed(gate, blank, t))
        assertEquals(State.CAPTURE, feed(gate, image(), 3200))
    }

    @Test fun noReceiptShowsFailureAndCanRecover() {
        val gate = AutoShutter()
        val empty = IntArray(w * h) { 65 }
        assertEquals(State.SEARCHING, feed(gate, empty, 0))
        assertEquals(State.REPOSITION, feed(gate, empty, 2800))
        assertEquals(State.CAPTURE, feed(gate, image(), 3000))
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
        assertEquals(State.CAPTURE, feed(gate, sharp, 150))
    }

    @Test fun afterConfirmationNewPrintTriggersWithoutAnyEmptyFrame() {
        val first = AutoShutter()
        val original = image()
        assertEquals(State.CAPTURE, feed(first, original, 0))
        val next = AutoShutter(BatchStep.NEXT, requireNotNull(first.captured))
        for (t in 3000L..6000L step 500L) assertEquals(State.WAITING, feed(next, original, t))
        val changed = original.copyOf()
        for (y in 90..115) for (x in 98..186) changed[y * w + x] = if (x % 8 < 4) 35 else 225
        assertEquals(State.CAPTURE, feed(next, changed, 6200))
    }

    @Test fun brightBackgroundAndSlowFramesCannotPermanentlyLockTheCamera() {
        val first = AutoShutter()
        assertEquals(State.CAPTURE, feed(first, image(), 0))
        val next = AutoShutter(BatchStep.NEXT, requireNotNull(first.captured))
        val table = image(print = false)
        for (t in 3000L..8000L step 1000L) {
            assertEquals(State.SEARCHING, feed(next, table, t))
            assertTrue(detector.paperVisible)
        }
        assertEquals(State.CAPTURE, feed(next, image(left = 110), 9000))
    }

    @Test fun confirmationDoesNotCaptureDuringMovementClippingOrLossOfFocus() {
        val gate = AutoShutter(BatchStep.CONFIRMING)
        for ((i, frame) in listOf(image(), image(left = 104), image(top = -20),
            image(print = false), image(paper = 162), image(tilt = 7)).withIndex()) {
            for (j in 0..5) assertEquals(State.WAITING, feed(gate, frame, (6L * i + j) * 200))
        }
    }

    @Test fun singleMissingFrameAndCameraPauseDoNotUnlockSavedReceipt() {
        val gate = AutoShutter(BatchStep.CONFIRMING)
        val empty = IntArray(w * h) { 70 }
        assertEquals(State.WAITING, feed(gate, empty, 0))
        assertEquals(State.WAITING, feed(gate, image(), 150))
        assertEquals(State.WAITING, feed(gate, empty, 300))
        assertEquals(State.WAITING, feed(gate, empty, 3000))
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
                if (feed(gate, sheet, time) == State.CAPTURE) {
                    shots++
                    gate = AutoShutter(BatchStep.CONFIRMING)
                }
            }
            assertEquals(index + 1, shots)
            assertEquals(State.WAITING, feed(gate, empty, time + 150))
            assertEquals(State.REMOVED, feed(gate, empty, time + 300))
            gate = AutoShutter(BatchStep.NEXT)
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
}
