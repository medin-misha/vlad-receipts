package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class FocusTimeoutTest {
    private val width = 120
    private val height = 180
    private val sheet = ReceiptDetector.Observation(Paper(16, 10, 104, 170), true, true)
    private val print = IntArray(width * height) {
        val x = it % width
        val y = it / width
        when {
            x !in 16..103 || y !in 10..169 -> 50
            x in 24..92 && x % 7 < 3 && y % 15 < 5 -> 42
            else -> 210
        }
    }

    @Test fun lateAutofocusCannotStartAnotherExposureAfterTimeout() = kotlinx.coroutines.runBlocking {
        var callback: ((FocusResult) -> Unit)? = null
        assertNull(awaitFocus(50) { callback = it })
        requireNotNull(callback).invoke(FocusResult.SUCCESS)
        assertEquals(FocusResult.SUCCESS, awaitFocus { it(FocusResult.SUCCESS) })
        assertEquals(FocusResult.UNSUPPORTED, awaitFocus { it(FocusResult.UNSUPPORTED) })
    }

    @Test fun sharpStationaryPrintShortensBothTimeoutsButStillNeedsFreshExposure() {
        val gate = AutoShutter()
        fun feed(t: Long) = gate.update(print, width, height, sheet, t)
        assertEquals(State.STEADY, feed(0))
        assertEquals(State.FOCUSING, feed(150))
        val first = requireNotNull(gate.focus)
        for (t in listOf(450L, 750L, 1050L, 1270L)) feed(t)
        assertSame(first, gate.focus)
        assertEquals(State.FOCUSING, feed(1350))
        val retry = requireNotNull(gate.focus)
        assertEquals(FocusPass.RETRY, retry.pass)
        first.result = FocusResult.SUCCESS
        for (t in listOf(1650L, 1950L, 2250L, 2470L)) assertEquals(State.FOCUSING, feed(t))
        assertSame(retry, gate.focus)
        assertEquals(State.FOCUSING, feed(2550))
        assertEquals(FocusPass.CONTINUOUS, gate.focus?.pass)
        retry.result = FocusResult.SUCCESS
        assertEquals(State.FOCUSING, feed(2850))
        assertEquals(State.FOCUSING, feed(3070))
        assertEquals(State.EXPOSURE, feed(3150))
        assertEquals(State.EXPOSURE, feed(3230))
        assertEquals(State.CAPTURE, feed(3310))
    }

    @Test fun uncertainBoundsOrChangedLightKeepTheFullTimeout() {
        val noEdges = sheet.copy(box = Paper(0, 0, width, height))
        val brighter = IntArray(print.size) { print[it] + 14 }
        for (seen in listOf(sheet, noEdges)) {
            val gate = AutoShutter()
            val later = if (seen == sheet) brighter else print
            gate.update(print, width, height, seen, 0)
            gate.update(print, width, height, seen, 150)
            val first = requireNotNull(gate.focus)
            for (t in 450L..1650L step 300L) {
                assertEquals(State.FOCUSING, gate.update(later, width, height, seen, t))
                assertSame(first, gate.focus)
            }
            assertEquals(State.FOCUSING, gate.update(later, width, height, seen, 1950))
            assertEquals(FocusPass.RETRY, gate.focus?.pass)
        }
    }
}
