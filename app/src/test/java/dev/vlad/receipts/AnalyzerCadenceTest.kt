package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import org.junit.Assert.*
import org.junit.Test

class AnalyzerCadenceTest {
    @Test fun rapidSearchAfterSaveSurvivesSheetRemovalWithoutExtendingTheDeadline() {
        val waiting = AnalyzerCadence(lastSaveMs = 5_000)
        assertTrue(waiting.accept(5_020, null))
        assertFalse(waiting.accept(5_079, State.WAITING, paper = true))
        assertTrue(waiting.accept(5_080, State.WAITING, paper = true))

        // Removing the paper replaces AnalysisRun, but the save time stays the same.
        val searching = AnalyzerCadence(lastSaveMs = 5_000)
        assertTrue(searching.accept(7_880, null))
        assertTrue(searching.accept(7_940, State.SEARCHING))
        assertFalse(searching.accept(8_000, State.SEARCHING))
        assertTrue(searching.accept(8_085, State.SEARCHING))
        assertTrue(searching.accept(8_145, State.SEARCHING, paper = true))
    }

    @Test fun firstFrameIsImmediateAndSkippedFramesDoNotPostponeTheNextSample() {
        val cadence = AnalyzerCadence()
        assertTrue(cadence.accept(0, null))
        assertFalse(cadence.accept(80, State.SEARCHING))
        assertFalse(cadence.accept(144, State.SEARCHING))
        assertTrue(cadence.accept(145, State.SEARCHING))
    }

    @Test fun paperAndAllActiveChecksUseSixtyMilliseconds() {
        val cadence = AnalyzerCadence()
        assertTrue(cadence.accept(0, null))
        var now = 0L
        for (state in listOf(State.SEARCHING, State.STEADY, State.FOCUSING, State.EXPOSURE)) {
            assertFalse(cadence.accept(now + 59, state, paper = true))
            now += 60
            assertTrue(cadence.accept(now, state, paper = true))
        }
        assertFalse(cadence.accept(now + 60, State.WAITING, paper = true))
        assertTrue(cadence.accept(now + 145, State.WAITING, paper = true))
    }

    @Test fun emptyTableRestoresIdleInterval() {
        val cadence = AnalyzerCadence()
        assertTrue(cadence.accept(0, null))
        assertTrue(cadence.accept(60, State.EXPOSURE))
        assertFalse(cadence.accept(120, State.SEARCHING))
        assertTrue(cadence.accept(205, State.SEARCHING))
    }
}
