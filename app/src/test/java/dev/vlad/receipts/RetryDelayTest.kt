package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Test

class RetryDelayTest {
    @Test fun consecutiveFailuresBackOffToFourSecondsUntilReset() {
        val retry = RetryDelay()
        assertEquals(listOf(1_200L, 1_800L, 2_700L, 4_000L, 4_000L), List(5) { retry.next() })

        retry.reset()
        assertEquals(1_200L, retry.next())
    }
}
