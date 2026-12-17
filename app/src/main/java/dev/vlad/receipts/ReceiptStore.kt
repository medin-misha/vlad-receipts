package dev.vlad.receipts

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore.Downloads
import android.provider.MediaStore.MediaColumns
import androidx.core.graphics.createBitmap
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class Receipt(val uri: Uri, val name: String, val timestamp: Long, val bytes: Long, val mimeType: String) {
    val isPhoto get() = mimeType == JPEG
}

private const val JPEG = "image/jpeg"
private const val PDF = "application/pdf"

/** OCR may still be reading the source. Keep only the output and two small
 * strip buffers, even for a stitched receipt. */
private suspend fun Bitmap.forJpeg(): Bitmap {
    val radius = (minOf(width, height) / 90).coerceIn(6, 24)
    if (minOf(width, height) <= 2 * radius) return this
    val rows = 128
    var pending: Bitmap? = null
    try {
        val pixels = IntArray(width * (rows + 2 * radius))
        val gray = IntArray(pixels.size)
        val result = createBitmap(width, height)
        pending = result
        for (y in 0 until height step rows) {
            currentCoroutineContext().ensureActive()
            val count = minOf(rows, height - y)
            val top = maxOf(0, y - radius)
            val read = minOf(height, y + count + radius) - top
            getPixels(pixels, 0, width, 0, top, width, read)
            enhancePrint(pixels, gray, width, read, radius)
            result.setPixels(pixels, (y - top) * width, width, 0, y, width, count)
        }
        return result.also { pending = null }
    } catch (_: OutOfMemoryError) {
        // Keep the photo if the device cannot fit a second raster.
        return this
    } finally {
        pending?.recycle()
    }
}

/** Raster dimensions for the viewer. PDF page dimensions are in points. */
internal fun previewSize(width: Int, height: Int, heapBytes: Long): Pair<Int, Int> {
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
            MediaColumns.DATE_ADDED, MediaColumns.SIZE, MediaColumns.MIME_TYPE
        )
        val where = "((${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.MIME_TYPE} IN (?, ?)) " +
            "OR (${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.MIME_TYPE} = ?)) " +
            "AND ${MediaColumns.IS_PENDING} = 0"
        return checkNotNull(resolver.query(
            collection, fields, where, arrayOf(folder, JPEG, PDF, legacyFolder, PDF),
            "${MediaColumns.DATE_ADDED} DESC, ${MediaColumns._ID} DESC"
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Receipt(
                        ContentUris.withAppendedId(collection, cursor.getLong(0)),
                        cursor.getString(1), cursor.getLong(2) * 1000, cursor.getLong(3), cursor.getString(4)
                    ))
                }
            }
        }
    }

    suspend fun save(
        bitmap: Bitmap, expectedRotation: Int = 0,
        beforePublish: suspend () -> Int = { expectedRotation },
        onPublished: (Uri) -> Unit = {}
    ): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Receipt_${LocalDateTime.now().format(stamp)}.jpg")
            put(MediaColumns.MIME_TYPE, JPEG)
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            fun encode(photo: Bitmap, rotation: Int) {
                val upright = try {
                    photo.turned(rotation)
                } catch (error: OutOfMemoryError) {
                    throw IllegalStateException("Insufficient memory to rotate photo", error)
                }
                try {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                        check(upright.compress(Bitmap.CompressFormat.JPEG, 95, output))
                    }
                } finally {
                    if (upright !== photo) upright.recycle()
                }
            }
            // Both encodes start from the same enhanced pixels, even if OCR
            // corrects the expected rotation after the first write.
            val photo = bitmap.forJpeg()
            try {
                encode(photo, expectedRotation)
                val actualRotation = beforePublish()
                if (actualRotation != expectedRotation) encode(photo, actualRotation)
            } finally {
                if (photo !== bitmap) photo.recycle()
            }
            currentCoroutineContext().ensureActive()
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

    fun preview(receipt: Receipt): Bitmap {
        val uri = receipt.uri
        val heap = Runtime.getRuntime().maxMemory()
        if (receipt.isPhoto) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                val (width, height) = previewSize(size.width, size.height, heap)
                if (width < size.width || height < size.height) decoder.setTargetSize(width, height)
            }
        }

        val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "r"))
        descriptor.use {
            PdfRenderer(it).use { renderer ->
                renderer.openPage(0).use { page ->
                    val (width, height) = previewSize(page.width, page.height, heap)
                    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }
}
