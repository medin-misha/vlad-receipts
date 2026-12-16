package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class ReceiptChangeTest {
    private val width = 241
    private val height = 321
    private val paper = Paper(28, 20, 212, 298)
    private val printed = Observation(paper, true, true)
    private val original = receipt(48)
    private val replacement = receipt(122)
    private val saved = PreviewSample(original, width)

    private fun receipt(column: Int) = IntArray(width * height) {
        val x = it % width
        val y = it / width
        when {
            x !in paper.left until paper.right || y !in paper.top until paper.bottom -> 64
            x in column..column + 66 && y in 55..266 && x % 9 < 4 && y % 21 < 8 -> 42
            else -> 207
        }
    }

    private fun AutoShutter.read(gray: IntArray, now: Long, seen: Observation = printed) =
        update(gray, width, height, seen, now)

    @Test fun replacementDoesNotRestartTheAnalyzerWhenTheBannerIsStillVisible() {
        val gate = AutoShutter(saved)
        assertEquals(State.WAITING, gate.read(original, 0))
        assertEquals(State.STEADY, gate.read(replacement, 150))
        assertEquals(State.FOCUSING, gate.read(replacement, 210))
        requireNotNull(gate.focus).result = FocusResult.SUCCESS
        for (now in 270L..570L step 60) assertEquals(State.EXPOSURE, gate.read(replacement, now))
        assertEquals(State.CAPTURE, gate.read(replacement, 630))
        assertNotNull(gate.captured)
        val next = AutoShutter(saved)
        assertEquals(State.WAITING, next.read(original, 450))
        assertEquals(State.STEADY, next.read(replacement, 600))
        assertEquals(State.FOCUSING, next.read(replacement, 750))
    }

    @Test fun clipMotionMissingPrintAndGapsRequireFreshEvidence() {
        val gate = AutoShutter(saved)
        assertEquals(State.STEADY, gate.read(replacement, 0))
        assertEquals(State.STEADY, gate.read(receipt(100), 150))
        assertEquals(State.SEARCHING, gate.read(replacement, 300, printed.copy(clipped = true)))
        assertEquals(State.STEADY, gate.read(replacement, 450))
        assertEquals(State.SEARCHING, gate.read(replacement, 600, printed.copy(printed = false)))
        assertEquals(State.STEADY, gate.read(replacement, 750))
        assertEquals(State.STEADY, gate.read(replacement, 1300))
        assertEquals(State.FOCUSING, gate.read(replacement, 1450))
        assertNull(gate.captured)
    }

    @Test fun exposureNoiseAndBackgroundChangesAreNotNewPrint() {
        val gate = AutoShutter(saved)
        val brighter = IntArray(original.size) { original[it] + 42 }
        val noisy = IntArray(original.size) { original[it] + (it % 21) - 10 }
        val background = IntArray(original.size) { if (original[it] == 64) it % 250 else original[it] }
        val faded = IntArray(original.size) { if (original[it] == 42) 197 else original[it] }
        var t = 0L
        for (frame in listOf(original, brighter, noisy, background, faded)) {
            repeat(3) {
                assertEquals(State.WAITING, gate.read(frame, t))
                t += 150
            }
        }
    }

    @Test fun removalIsDistinctFromReplacingThePrint() {
        val gate = AutoShutter(saved)
        val empty = IntArray(original.size) { 64 }
        val missing = Observation(null, false, false)
        assertEquals(State.STEADY, gate.read(replacement, 0))
        assertEquals(State.SEARCHING, gate.read(empty, 150, missing))
        assertEquals(State.STEADY, gate.read(replacement, 300))
        assertEquals(State.SEARCHING, gate.read(empty, 450, missing))
        assertEquals(State.REMOVED, gate.read(empty, 600, missing))
    }
}
