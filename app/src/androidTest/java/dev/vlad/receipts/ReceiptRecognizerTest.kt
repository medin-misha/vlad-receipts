package dev.vlad.receipts

import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReceiptRecognizerTest {
    @Test fun repeatedAutoCaptureStartsOneWarmupAndSharesOneClient() = runBlocking {
        val owner = Job()
        var creations = 0
        val reader = ReceiptRecognizer(CoroutineScope(owner + Dispatchers.IO)) {
            creations++
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        try {
            val warmup = reader.warmUp()
            assertSame(warmup, reader.warmUp())
            warmup.join()
            assertFalse(warmup.isCancelled)
            assertEquals(1, creations)
            assertSame(reader.value, reader.value)
            assertEquals(1, creations)
        } finally {
            owner.cancel()
            owner.join()
        }
    }

    @Test fun failedWarmupDoesNotPreventRealClientInitialization() = runBlocking {
        val owner = Job()
        var creations = 0
        val reader = ReceiptRecognizer(CoroutineScope(owner + Dispatchers.IO)) {
            if (++creations == 1) error("Simulated initialization failure")
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        try {
            reader.warmUp().join()
            assertTrue(owner.isActive)
            assertNotNull(reader.value)
            assertEquals(2, creations)
        } finally {
            owner.cancel()
            owner.join()
        }
    }
}
