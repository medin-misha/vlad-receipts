package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptMotionTest {
    private val motion = ReceiptMotion(useOpenCv = false)
    private val w = 120
    private val h = 160
    private val box = Paper(30, 10, 90, 150)
    private fun frame(dx: Int = 0, dy: Int = 0) = IntArray(w * h) {
        val x = it % w - dx
        val y = it / w - dy
        when {
            x !in 30..89 || y !in 10..149 -> 65
            x in 38..80 && y in 25..130 && x % 7 < 3 && y % 15 < 5 -> 40
            else -> 220
        }
    }

    @Test fun smallNoiseAndMotionOutsidePaperDoNotPreventCapture() {
        val gray = frame()
        assertFalse(motion.steady(gray, w, h, box))
        for (i in gray.indices) gray[i] += if (i % w < 30) 100 else i % 9 - 4
        assertTrue(motion.steady(gray, w, h, box))
        motion.reset()
        assertFalse(motion.steady(gray, w, h, box))
    }

    @Test fun onePixelTremorIsFineButContinuousDriftResetsTheReference() {
        assertFalse(motion.steady(frame(), w, h, box))
        assertTrue(motion.steady(frame(-1, 1), w, h, box))
        assertTrue(motion.steady(frame(1, -1), w, h, box))
        assertTrue(motion.steady(frame(), w, h, box))
        assertTrue(motion.steady(frame(1), w, h, box))
        assertFalse(motion.steady(frame(2), w, h, box))
        assertTrue(motion.steady(frame(2), w, h, box))
    }

    @Test fun longReceiptCanChangeOutlineWhileTheInkStaysPut() {
        assertFalse(motion.steady(frame(), w, h, box))
        val expanded = Paper(25, 4, 95, 156)
        assertTrue(motion.steady(frame(), w, h, expanded))
        assertFalse(motion.steady(frame(dy = 3), w, h, expanded))
    }

    @Test fun movingTextInReusedBufferRequiresAnotherStillFrame() {
        val gray = frame()
        val full = Paper(0, 0, w, h)
        assertFalse(motion.steady(gray, w, h, full))
        frame(dx = 2).copyInto(gray)
        assertFalse(motion.steady(gray, w, h, full))
        frame(dx = 2, dy = 3).copyInto(gray)
        assertFalse(motion.steady(gray, w, h, full))
        assertTrue(motion.steady(gray, w, h, full))
        assertFalse(motion.steady(gray, h, w, Paper(0, 0, h, w)))
    }

    @Test fun shiftedBoxWithRepeatingPrintAndBlankFramesAreUnreliable() {
        assertFalse(motion.steady(frame(), w, h, box))
        assertFalse(motion.steady(frame(7), w, h, Paper(37, 10, 97, 150)))
        val blank = IntArray(w * h) { 220 }
        repeat(2) { assertFalse(motion.steady(blank, w, h, box)) }
    }

    @Test fun oneWaveringBoundaryStillRequiresStationaryText() {
        val wider = box.copy(bottom = box.bottom + 6)
        assertFalse(motion.steady(frame(), w, h, box))
        assertTrue(motion.steady(frame(), w, h, wider))
        assertFalse(motion.steady(frame(dx = 2), w, h, box))
        assertFalse(motion.steady(frame(dx = 2), w, h, box.copy(top = 0)))
    }

    @Test fun lensSweepCanKeepAnAfRequestButDoesNotAuthorizeCapture() {
        val sharp = frame()
        val blurred = IntArray(sharp.size) { i ->
            if (i % w !in 2 until w - 2 || i / w !in 2 until h - 2) sharp[i]
            else (-2..2).sumOf { y -> (-2..2).sumOf { x -> sharp[i + y * w + x] } } / 25
        }
        assertFalse(motion.steady(sharp, w, h, box))
        assertFalse(motion.focusBreathing)
        assertFalse(motion.steady(blurred, w, h, box))
        assertTrue(motion.focusBreathing)
        assertFalse(motion.steady(sharp, w, h, box))
        assertTrue(motion.focusBreathing)
        assertTrue(motion.steady(sharp, w, h, box))
        assertFalse(motion.focusBreathing)
        assertFalse(motion.steady(blurred, w, h, box.copy(left = 35, right = 95)))
        assertFalse(motion.focusBreathing)
    }

    @Test fun realMotionContrastAndMissingInkAreNotLensSweeps() {
        val sharp = frame()
        val dim = IntArray(sharp.size) { sharp[it] / 2 }
        for (other in listOf(frame(dx = 2), frame(dy = 3), dim, IntArray(sharp.size) { 200 })) {
            motion.reset()
            motion.steady(sharp, w, h, box)
            assertFalse(motion.steady(other, w, h, box))
            assertFalse(motion.focusBreathing)
        }
    }
}
