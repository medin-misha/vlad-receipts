package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.util.Log
import androidx.core.graphics.createBitmap
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.roundToInt

/** OCR can still be reading source. Process stripes without changing that bitmap. */
private class PdfRaster(private val source: Bitmap, private val paper: PdfPaper, rectified: Boolean) {
    private val crop = if (rectified) ReceiptDetector.Paper(0, 0, source.width, source.height) else paper.bounds
    val width = crop.width
    val height = crop.height
    val rows = maxOf(1, 16_384 / width)

    fun read(argb: IntArray, y: Int, count: Int) {
        source.getPixels(argb, 0, width, crop.left, crop.top + y, width, count)
        paper.enhance(argb, width * count)
    }

    fun copyTo(target: Bitmap) {
        val argb = IntArray(width * rows)
        for (y in 0 until height step rows) {
            val count = minOf(rows, height - y)
            read(argb, y, count)
            target.setPixels(argb, 0, width, 0, y, width, count)
        }
    }
}

/** Each call to open must start a fresh, truncated stream. Publish only after it closes. */
internal fun writeReceiptPdf(bitmap: Bitmap, automatic: Boolean, open: () -> OutputStream) {
    val paper = DetailSample(bitmap).let {
        PdfPaper(it.gray, it.width, it.height, bitmap.width, bitmap.height)
    }
    val aligned = paper.warp?.let { alignForPdf(bitmap, it) }
    try {
        val image = PdfRaster(aligned ?: bitmap, paper, aligned != null)
        val stream = automatic && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true
        writePage(image, stream, open)
    } finally {
        aligned?.recycle()
    }
}

private fun alignForPdf(bitmap: Bitmap, warp: ReceiptWarp): Bitmap? {
    if (OpenCvRuntime.available) return warpReceipt(bitmap, warp)
    val w = bitmap.width
    val h = bitmap.height
    if (maxOf(w, h) > ReceiptRectifier.MAX_SIDE) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val result = ReceiptRectifier.rectify(pixels, w, h, warp) ?: return null
    return Bitmap.createBitmap(result.pixels, result.width, result.height, Bitmap.Config.ARGB_8888)
}

private fun writePage(image: PdfRaster, stream: Boolean, open: () -> OutputStream) {
    // Set the page proportions after removing the background.
    val scale = 900f / maxOf(image.width, image.height)
    val w = (image.width * scale).roundToInt().coerceAtLeast(1)
    val h = (image.height * scale).roundToInt().coerceAtLeast(1)
    if (stream && maxOf(image.width, image.height) <= 4096) {
        try {
            open().buffered(32 * 1024).use { output ->
                if (writeRgbPage(image, w, h, DataOutputStream(output))) return
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("ReceiptPdf", "Retrying with Android PDF encoder", error)
        }
    }

    val prepared = createBitmap(image.width, image.height)
    try {
        image.copyTo(prepared)
        writeAndroidPage(prepared, w, h, open)
    } finally {
        prepared.recycle()
    }
}

private fun writeAndroidPage(bitmap: Bitmap, w: Int, h: Int, open: () -> OutputStream) {
    val document = PdfDocument()
    try {
        val page = document.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
        try {
            page.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, w.toFloat(), h.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG))
        } finally {
            document.finishPage(page)
        }
        open().use { document.writeTo(it) }
    } finally {
        document.close()
    }
}

// Skia sRGB profile from Android 15 PdfDocument. DeviceRGB renders differently in PdfRenderer.
private val srgbProfile by lazy {
    checkNotNull(ReceiptStore::class.java.getResourceAsStream("/dev/vlad/receipts/srgb.icc"))
        .use { it.readBytes() }
}

/** One opaque RGB image. An indirect length keeps the compressed stream off the heap. */
private fun writeRgbPage(image: PdfRaster, w: Int, h: Int, out: DataOutputStream): Boolean {
    val offsets = IntArray(8)
    fun begin(id: Int) {
        offsets[id] = out.size()
        out.writeBytes("$id 0 obj\n")
    }
    out.writeBytes("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n")
    begin(1)
    out.writeBytes("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
    begin(2)
    out.writeBytes("<< /Type /Pages /Count 1 /Kids [3 0 R] >>\nendobj\n")
    begin(3)
    out.writeBytes("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] " +
        "/Resources << /XObject << /Photo 5 0 R >> >> /Contents 4 0 R >>\nendobj\n")
    begin(4)
    // Match Canvas.drawBitmap's source-to-page float scale and the PDF Y axis.
    val sx = w.toFloat() / image.width * image.width
    val sy = h.toFloat() / image.height * image.height
    val draw = "q 1 0 0 -1 0 $h cm $sx 0 0 -$sy 0 $sy cm /Photo Do Q\n"
    out.writeBytes("<< /Length ${draw.length} >>\nstream\n${draw}endstream\nendobj\n")
    begin(5)
    out.writeBytes("<< /Type /XObject /Subtype /Image /Width ${image.width} /Height ${image.height} " +
        "/ColorSpace [/ICCBased 7 0 R] /BitsPerComponent 8 /Filter /FlateDecode /Length 6 0 R >>\nstream\n")
    val start = out.size()
    if (!deflateOpaquePixels(image, out)) return false
    val length = out.size() - start
    out.writeBytes("\nendstream\nendobj\n")
    begin(6)
    out.writeBytes("$length\nendobj\n")
    begin(7)
    out.writeBytes("<< /N 3 /Alternate /DeviceRGB /Length ${srgbProfile.size} >>\nstream\n")
    out.write(srgbProfile)
    out.writeBytes("\nendstream\nendobj\n")
    val xref = out.size()
    out.writeBytes("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
    for (id in 1 until offsets.size) out.writeBytes(offsets[id].toString().padStart(10, '0') + " 00000 n \n")
    out.writeBytes("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return true
}

private fun deflateOpaquePixels(image: PdfRaster, out: OutputStream): Boolean {
    val width = image.width
    val rows = image.rows
    val argb = IntArray(width * rows)
    val rgb = ByteArray(argb.size * 3)
    val deflater = Deflater(Deflater.BEST_SPEED)
    try {
        val stream = DeflaterOutputStream(out, deflater, 32 * 1024)
        for (y in 0 until image.height step rows) {
            val count = minOf(rows, image.height - y)
            image.read(argb, y, count)
            var n = 0
            for (i in 0 until count * width) {
                val color = argb[i]
                // OpenCV bitmaps can have an alpha channel even for opaque camera data.
                if (color ushr 24 != 255) return false
                rgb[n++] = (color ushr 16).toByte()
                rgb[n++] = (color ushr 8).toByte()
                rgb[n++] = color.toByte()
            }
            stream.write(rgb, 0, n)
        }
        stream.finish()
        return true
    } finally {
        deflater.end()
    }
}
