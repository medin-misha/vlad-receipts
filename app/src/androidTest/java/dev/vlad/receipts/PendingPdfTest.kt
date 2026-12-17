package dev.vlad.receipts

import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PendingPdfTest {
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val store = ReceiptStore(resolver)

    private fun exists(uri: Uri): Boolean =
        checkNotNull(resolver.query(uri, arrayOf(MediaColumns._ID), null, null, null)).use { it.moveToFirst() }

    @Suppress("DEPRECATION")
    private fun pendingIds(): Set<Long> {
        val collection = android.provider.MediaStore.setIncludePending(Downloads.EXTERNAL_CONTENT_URI)
        return checkNotNull(resolver.query(
            collection, arrayOf(MediaColumns._ID), "${MediaColumns.IS_PENDING}=1", null, null
        )).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getLong(0)) } }
    }

    @Test fun rejectionAndSeriesFailureRemoveTheNewDownload() = runBlocking {
        val image = createBitmap(240, 480).apply { eraseColor(Color.WHITE) }
        try {
            val initial = pendingIds()
            var published: Uri? = null
            try {
                store.save(image, automatic = true, beforePublish = {
                    assertEquals(1, (pendingIds() - initial).size)
                    throw CancellationException("Test rejection")
                }) { published = it }
                fail("Rejected PDF was published")
            } catch (_: CancellationException) {
                assertNull(published)
                assertEquals(initial, pendingIds())
            }

            try {
                store.save(image, automatic = true) { uri ->
                    published = uri
                    assertTrue(exists(uri))
                    error("Test database failure")
                }
                fail("Database failure was ignored")
            } catch (_: IllegalStateException) {
                assertFalse(exists(checkNotNull(published)))
                assertEquals(initial, pendingIds())
            }
        } finally {
            image.recycle()
        }
    }
}
