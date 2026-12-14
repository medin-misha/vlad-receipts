package dev.vlad.receipts

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns
import androidx.core.graphics.createBitmap
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.roundToInt

data class Receipt(val uri: Uri, val name: String, val timestamp: Long, val bytes: Long)

/** Operations on the app's own shared downloads. Call on an IO dispatcher. */
class ReceiptStore(private val resolver: ContentResolver) {
    private val folder = "${Environment.DIRECTORY_DOWNLOADS}/Чеки/"
    private val collection = Downloads.EXTERNAL_CONTENT_URI
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

    fun list(): List<Receipt> {
        val fields = arrayOf(
            MediaColumns._ID, MediaColumns.DISPLAY_NAME,
            MediaColumns.DATE_ADDED, MediaColumns.SIZE
        )
        val where = "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.MIME_TYPE} = ? " +
            "AND ${MediaColumns.IS_PENDING} = 0"
        return checkNotNull(resolver.query(
            collection, fields, where, arrayOf(folder, "application/pdf"),
            "${MediaColumns.DATE_ADDED} DESC, ${MediaColumns._ID} DESC"
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Receipt(
                        ContentUris.withAppendedId(collection, cursor.getLong(0)),
                        cursor.getString(1), cursor.getLong(2) * 1000, cursor.getLong(3)
                    ))
                }
            }
        }
    }

    fun save(bitmap: Bitmap, onPublished: (Uri) -> Unit = {}): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Чек_${LocalDateTime.now().format(stamp)}.pdf")
            put(MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            val document = PdfDocument()
            try {
                // Keep the original aspect ratio including tall, narrow receipts.
                val scale = 900f / max(bitmap.width, bitmap.height)
                val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
                val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
                try {
                    page.canvas.drawColor(Color.WHITE)
                    page.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, width.toFloat(), height.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG))
                } finally {
                    document.finishPage(page)
                }
                checkNotNull(resolver.openOutputStream(uri)).use { document.writeTo(it) }
            } finally {
                document.close()
            }
            val ready = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1)
            onPublished(uri)
            return uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    fun delete(receipt: Receipt) {
        check(resolver.delete(receipt.uri, null, null) == 1)
    }

    fun preview(uri: Uri): Bitmap {
        val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "r"))
        descriptor.use {
            PdfRenderer(it).use { renderer ->
                renderer.openPage(0).use { page ->
                    val scale = 2400f / max(page.width, page.height)
                    val bitmap = createBitmap(
                        (page.width * scale).roundToInt().coerceAtLeast(1),
                        (page.height * scale).roundToInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }
}
