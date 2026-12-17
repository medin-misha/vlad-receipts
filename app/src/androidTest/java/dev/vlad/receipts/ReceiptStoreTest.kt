package dev.vlad.receipts

import android.content.ContentValues
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReceiptStoreTest {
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

    @Test fun jpegEnhancesPrintOnceAcrossStripsAndRotationCorrections() = runBlocking {
        val paper = Color.rgb(232, 232, 232)
        val ink = Color.rgb(152, 152, 152)
        val image = createBitmap(240, 392).apply { eraseColor(paper) }
        Canvas(image).drawRect(80f, 20f, 85f, 372f, Paint().apply { color = ink })
        try {
            for (rotation in listOf(0, 90)) {
                val uri = store.save(image, beforePublish = {
                    assertEquals(ink, image.getPixel(82, 128))
                    rotation
                })
                try {
                    val saved = store.preview(store.list().single { it.uri == uri })
                    try {
                        fun level(x: Int, y: Int) = Color.red(if (rotation == 0) saved.getPixel(x, y)
                            else saved.getPixel(image.height - 1 - y, x))
                        for (y in listOf(62, 127, 128, 255, 256, 350)) {
                            assertEquals(232.0, level(50, y).toDouble(), 3.0)
                            assertEquals(132.0, level(82, y).toDouble(), 3.0)
                        }
                        assertEquals(ink, image.getPixel(82, 128))
                    } finally {
                        saved.recycle()
                    }
                } finally {
                    resolver.delete(uri, null, null)
                }
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun reviewAndJpegKeepASmallMarginOnAllSides() = runBlocking {
        val image = createBitmap(720, 1200).apply { eraseColor(Color.DKGRAY) }
        val canvas = Canvas(image)
        val paint = Paint().apply { color = Color.WHITE }
        canvas.drawRect(140f, 90f, 580f, 1110f, paint)
        paint.color = Color.BLACK
        paint.textSize = 30f
        for (y in 160..1060 step 48) canvas.drawText("TEST ITEM     1.99", 170f, y.toFloat(), paint)
        val review = Scan(image, Quality.CLEAR, true).forReview()
        assertTrue(image.isRecycled)
        val uri = store.save(review.image)
        try {
            val receipt = store.list().single { it.uri == uri }
            assertEquals("image/jpeg", receipt.mimeType)
            assertTrue(receipt.name.endsWith(".jpg"))
            val saved = store.preview(receipt)
            try {
                assertEquals(462, review.image.width)
                assertEquals(1042, review.image.height)
                assertEquals(review.image.width, saved.width)
                assertEquals(review.image.height, saved.height)
                for ((x, y) in listOf(4 to 500, 457 to 500, 230 to 4, 230 to 1037)) {
                    assertTrue(Color.red(saved.getPixel(x, y)) < 80)
                }
                assertTrue(Color.red(saved.getPixel(440, 500)) > 240)
            } finally {
                saved.recycle()
            }
        } finally {
            resolver.delete(uri, null, null)
            review.release()
        }
    }

    @Test fun legacyPagesStillOpenFromBothDownloadFolders() {
        for (folder in listOf("Receipts", "Чеки")) {
            val values = ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, "legacy-test.pdf")
                put(MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaColumns.RELATIVE_PATH, "Download/$folder/")
                put(MediaColumns.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(Downloads.EXTERNAL_CONTENT_URI, values))
            try {
                // A solid test page stands in for an existing download.
                val document = PdfDocument()
                try {
                    val page = document.startPage(PdfDocument.PageInfo.Builder(100, 200, 1).create())
                    page.canvas.drawColor(Color.BLUE)
                    document.finishPage(page)
                    checkNotNull(resolver.openOutputStream(uri)).use(document::writeTo)
                } finally {
                    document.close()
                }
                val ready = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
                assertEquals(1, resolver.update(uri, ready, null, null))
                val receipt = store.list().single { it.uri == uri }
                assertFalse(receipt.isPhoto)
                val page = store.preview(receipt)
                try {
                    assertEquals(2.0 * page.width, page.height.toDouble(), 1.0)
                    assertEquals(Color.BLUE, page.getPixel(page.width / 2, page.height / 2))
                } finally {
                    page.recycle()
                }
            } finally {
                resolver.delete(uri, null, null)
            }
        }
    }

    @Test fun rejectionAndSeriesFailureRemoveTheNewDownload() = runBlocking {
        val image = createBitmap(240, 480).apply { eraseColor(Color.WHITE) }
        try {
            val initial = pendingIds()
            var published: Uri? = null
            try {
                store.save(image, beforePublish = {
                    assertEquals(1, (pendingIds() - initial).size)
                    throw CancellationException("Test rejection")
                }) { published = it }
                fail("Rejected photo was published")
            } catch (_: CancellationException) {
                assertNull(published)
                assertEquals(initial, pendingIds())
            }

            try {
                store.save(image) { uri ->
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
