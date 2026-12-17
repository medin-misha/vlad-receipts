package dev.vlad.receipts

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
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

/** Raster dimensions for the viewer. PDF page dimensions are in points. */
internal fun pdfPreviewSize(width: Int, height: Int, heapBytes: Long): Pair<Int, Int> {
    require(width > 0 && height > 0 && heapBytes > 0)
    val aspect = minOf(width, height).toDouble() / maxOf(width, height)
    fun shortSide(longSide: Int) = (longSide * aspect).roundToInt().coerceAtLeast(1)

    // Reserve half the heap for everything besides the three ARGB_8888 pager images.
    val pixels = heapBytes / 2 / (3 * 4)
    // Beyond 2:1, aim for 2048 pixels across the paper, up to 8000 along it.
    var high = (2048 / aspect).roundToInt().coerceIn(4096, 8000)
    var low = 1
    while (low < high) {
        val side = (low + high + 1) / 2
        if (side * shortSide(side) <= pixels) low = side else high = side - 1
    }
    return if (width <= height) shortSide(low) to low else low to shortSide(low)
}

/** Operations on the app's own shared downloads. Call on an IO dispatcher. */
class ReceiptStore(private val resolver: ContentResolver) {
    private val folder = "${Environment.DIRECTORY_DOWNLOADS}/Receipts/"
    // Keep PDFs from versions before 0.12 visible without moving them.
    private val legacyFolder = "${Environment.DIRECTORY_DOWNLOADS}/Чеки/"
    private val collection = Downloads.EXTERNAL_CONTENT_URI
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

    fun list(): List<Receipt> {
        val fields = arrayOf(
            MediaColumns._ID, MediaColumns.DISPLAY_NAME,
            MediaColumns.DATE_ADDED, MediaColumns.SIZE
        )
        val where = "${MediaColumns.RELATIVE_PATH} IN (?, ?) AND ${MediaColumns.MIME_TYPE} = ? " +
            "AND ${MediaColumns.IS_PENDING} = 0"
        return checkNotNull(resolver.query(
            collection, fields, where, arrayOf(folder, legacyFolder, "application/pdf"),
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

    suspend fun save(
        bitmap: Bitmap, automatic: Boolean = false, beforePublish: suspend () -> Unit = {},
        onPublished: (Uri) -> Unit = {}
    ): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Receipt_${LocalDateTime.now().format(stamp)}.pdf")
            put(MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            writeReceiptPdf(bitmap, automatic) {
                // A fallback after a partial encode must truncate the still-pending file.
                checkNotNull(resolver.openOutputStream(uri, "wt"))
            }
            // Keep the row invisible until OCR and the duplicate check have passed.
            beforePublish()
            val ready = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1)
            onPublished(uri)
            return uri
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }.onFailure { error.addSuppressed(it) }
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
                    val (width, height) = pdfPreviewSize(page.width, page.height, Runtime.getRuntime().maxMemory())
                    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }
}
