package dev.vlad.receipts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AutomaticSaveTest {
    private val receipt = checkNotNull(ReceiptText.signature(listOf("TEST SHOP", "Tea 1.00", "TOTAL 1.00")))

    private class Writer {
        val prepared = CompletableDeferred<Unit>()
        var published = false
        var closed = false
        suspend fun write(beforePublish: suspend () -> Unit) {
            try {
                prepared.complete(Unit)
                beforePublish()
                published = true
            } finally {
                closed = true
            }
        }
    }

    @Test fun preparesDuringReadingAndPublishesOnlyAfterApproval() = runBlocking {
        val writer = Writer()
        var accepted = false
        val result = saveAutomatic(Dispatchers.IO, null, read = {
            withTimeout(5000) { writer.prepared.await() }
            assertFalse(writer.published)
            receipt
        }, write = writer::write, accepted = { accepted = true })
        assertEquals(AutomaticSave.Saved(receipt), result)
        assertTrue(accepted && writer.published && writer.closed)
    }

    @Test fun rejectionAlwaysJoinsTheWriterBeforeTheImageCanBeReleased() = runBlocking {
        for (signature in listOf(null, receipt)) {
            val writer = Writer()
            val result = saveAutomatic(Dispatchers.IO, receipt, read = {
                withTimeout(5000) { writer.prepared.await() }
                signature
            }, write = writer::write, accepted = { fail() })
            assertEquals(if (signature == null) AutomaticSave.Unreadable else AutomaticSave.Duplicate, result)
            assertFalse(writer.published)
            assertTrue(writer.closed)
        }
    }

    @Test fun readExceptionAndCancellationBothRollBack() = runBlocking {
        for (cancel in listOf(true, false)) {
            val writer = Writer()
            val task = launch {
                try {
                    saveAutomatic(Dispatchers.IO, null, read = {
                        withTimeout(5000) { writer.prepared.await() }
                        if (cancel) awaitCancellation()
                        throw BlurredText()
                    }, write = writer::write, accepted = { fail() })
                    fail()
                } catch (_: BlurredText) {
                    assertFalse(cancel)
                }
            }
            withTimeout(5000) { writer.prepared.await() }
            if (cancel) task.cancelAndJoin() else task.join()
            assertFalse(writer.published)
            assertTrue(writer.closed)
        }
    }

    @Test fun writeFailureMattersOnlyForAnAcceptedReceipt() = runBlocking {
        val failure = IllegalStateException("test write failure")
        for (previous in listOf(null, receipt)) {
            val failed = CompletableDeferred<Unit>()
            try {
                val result = saveAutomatic(Dispatchers.IO, previous, read = {
                    withTimeout(5000) { failed.await() }
                    receipt
                }, write = {
                    failed.complete(Unit)
                    throw failure
                }, accepted = {})
                assertNotNull(previous)
                assertEquals(AutomaticSave.Duplicate, result)
            } catch (error: ReceiptSaveFailure) {
                assertNull(previous)
                // Coroutine stack-trace recovery may wrap the original exception.
                assertTrue(generateSequence(error.cause) { it.cause }.any { it === failure })
            }
        }
    }
}
