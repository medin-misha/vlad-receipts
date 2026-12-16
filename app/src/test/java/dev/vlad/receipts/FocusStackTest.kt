package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusStackTest {
    @Test fun aSingleStrokeOnPaperBlocksTheCut() {
        val line = ByteArray(300) { if (it in 50..249) 220.toByte() else 70 }
        assertTrue(blankPaper(line))
        line[237] = 90
        assertFalse(blankPaper(line))
        assertFalse(blankPaper(ByteArray(300) { 80 }))
    }

    @Test fun theGapMustBeWideEnoughOnBothSidesOfTheCut() {
        assertNull(focusGap(1200) { it in 0..300 || it in 598..602 })
        assertEquals(607, focusGap(1200) { it in 550..560 || it in 604..609 })
        assertEquals(600, focusGap(1200) { it in 575..625 })
    }

    @Test fun requireConsistentGainsAcrossSeparateRows() {
        val votes = FocusVotes()
        assertTrue(votes.add(0, 60.0, 35.0, .998))
        assertTrue(votes.add(0, 56.0, 31.0, .994))
        assertTrue(votes.add(1, 49.0, 48.0, .995))
        assertEquals(0, votes.winner())
        assertTrue(votes.add(2, 45.0, 33.0, .999))
        assertEquals(1, votes.winner())
        assertFalse(votes.add(3, 32.0, 47.0, .997))
    }

    @Test fun mismatchedOrMissingDetailVetoesEvenLargeGains() {
        val votes = FocusVotes()
        assertTrue(votes.add(0, 31.0, 58.0, .998))
        assertTrue(votes.add(1, 33.0, 55.0, .998))
        assertEquals(-1, votes.winner())
        assertFalse(votes.add(2, 30.0, 56.0, .91))
        assertFalse(votes.add(2, 0.0, 56.0, 1.0))
    }
}
