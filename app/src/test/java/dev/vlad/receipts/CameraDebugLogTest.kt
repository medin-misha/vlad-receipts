package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class CameraDebugLogTest {
    private var time = 1_000L
    private val sessions = CameraDebugSessions { time }

    @Test fun exportIsAnIsolatedSnapshotEvenAfterLateCallbacks() {
        assertNull(sessions.current)
        sessions.enable(true)
        val first = sessions.current!!
        time += 75
        first.record("AF SUCCESS")
        val snapshot = first.export()
        assertTrue(snapshot.contains("+75 ms  AF SUCCESS"))
        sessions.enable(true)
        assertSame(first, sessions.current)
        first.record("Photo saved")
        assertFalse(snapshot.contains("Photo saved"))
        sessions.enable(false)
        assertNull(sessions.current)
        val finished = first.export()
        assertTrue(finished.contains("Photo saved"))
        assertTrue(finished.endsWith("Session ended\n"))

        sessions.enable(true)
        val second = sessions.current!!
        first.record("Late callback")
        second.record("DUPLICATE")
        assertEquals(listOf(second, first), sessions.recent)
        assertEquals(finished, sessions.recent.last().export())
        assertTrue(second.export().contains("+0 ms  DUPLICATE"))
        assertFalse(second.export().contains("AF SUCCESS"))
    }

    @Test fun recentSessionsAreBoundedAndEmptySessionsDoNotEvictLogs() {
        repeat(7) {
            sessions.enable(true)
            sessions.current!!.record("CAPTURE")
            sessions.enable(false)
        }
        sessions.enable(true)
        sessions.enable(false)
        assertEquals(listOf(7, 6, 5, 4, 3), sessions.recent.map { it.id })
    }

    @Test fun longSessionRetainsWholeRecentEventsWithTruncationNotice() {
        sessions.enable(true)
        val log = sessions.current!!
        repeat(5_000) { log.record("event=$it") }
        val text = log.export()
        assertTrue(text.length < 65_000)
        assertTrue(text.contains("earlier events omitted"))
        assertFalse(text.contains("event=0\n"))
        assertTrue(text.endsWith("event=4999\n"))
    }

    @Test fun stableFramesAreThrottledButChangesAndPeriodicSamplesAreRecorded() {
        sessions.enable(true)
        val log = sessions.current!!
        val frame = CameraDiagnostics(PreviewViewport(120, 180, 90), null, Detection.NONE,
            null, null, LensReading.UNKNOWN, null, 0, -1, null, null,
            listOf(AutoShutter.State.SEARCHING), 0)
        log.sample(frame)
        time += 100
        log.sample(frame.copy(elapsedMs = 100))
        time += 100
        val changed = frame.copy(detection = Detection.PAPER, lastReset = FocusReset.PRINT_LOST)
        log.sample(changed)
        time += 2_000
        log.sample(changed.copy(elapsedMs = 2_000))
        val events = log.export().lineSequence().filter { it.startsWith("+") }.toList()
        assertEquals(3, events.size)
        assertTrue(events[0].contains("SEARCHING detection=NONE"))
        assertTrue(events[1].contains("lastReset=PRINT_LOST"))
        assertTrue(events[2].contains("stageMs=2000"))
    }
}
