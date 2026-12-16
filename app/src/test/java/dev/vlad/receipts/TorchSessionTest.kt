package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class TorchSessionTest {
    @Test fun autoStartsLitUnlessUnavailableAndAllowsGlareOverride() {
        val session = TorchSession(automatic = true)
        assertTrue(session.needsChange(available = true, actual = false))
        assertFalse(session.needsChange(available = false, actual = false))
        assertFalse(session.needsChange(available = true, actual = true))
        session.wanted = false
        assertTrue(session.needsChange(available = true, actual = true))
        assertFalse(session.needsChange(available = true, actual = false))
        assertTrue(TorchSession(automatic = true).wanted)
        assertFalse(TorchSession(automatic = false).wanted)
    }

    @Test fun bothAcknowledgementAndObservedStateAreRequired() {
        for (on in listOf(true, false)) {
            val command = TorchCommand(on)
            assertFalse(command.finished(on))
            command.acknowledged = true
            assertFalse(command.finished(!on))
            assertTrue(command.finished(on))
        }
    }
}
