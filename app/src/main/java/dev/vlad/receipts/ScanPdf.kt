package dev.vlad.receipts

import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

internal class JpegPage(val width: Int, val height: Int, val open: () -> InputStream)

/** Embed the scanner's RGB JPEG streams without decoding or recompressing whole pages. */
internal fun writePages(pages: List<JpegPage>, destination: OutputStream) {
    require(pages.isNotEmpty())
    val output = object : FilterOutputStream(destination) {
        var offset = 0L
        override fun write(b: Int) { out.write(b); offset++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); offset += len }
    }
    fun emit(text: String) = output.write(text.toByteArray(Charsets.US_ASCII))
    val offsets = mutableListOf<Long>()
    fun begin() {
        offsets.add(output.offset)
        emit("${offsets.size} 0 obj\n")
    }

    emit("%PDF-1.4\n")
    begin()
    emit("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
    begin()
    val refs = pages.indices.joinToString(" ") { "${3 + 4 * it} 0 R" }
    emit("<< /Type /Pages /Count ${pages.size} /Kids [$refs] >>\nendobj\n")
    pages.forEachIndexed { index, page ->
        require(page.width > 0 && page.height > 0)
        val id = 3 + 4 * index
        val scale = 842.0 / maxOf(page.width, page.height)
        val w = (page.width * scale).toInt().coerceAtLeast(1)
        val h = (page.height * scale).toInt().coerceAtLeast(1)
        begin()
        emit("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] /Contents ${id+1} 0 R " +
            "/Resources << /XObject << /Scan ${id+2} 0 R >> >> >>\nendobj\n")
        val draw = "q $w 0 0 $h 0 0 cm /Scan Do Q\n"
        begin()
        emit("<< /Length ${draw.length} >>\nstream\n${draw}endstream\nendobj\n")
        begin()
        emit("<< /Type /XObject /Subtype /Image /ColorSpace /DeviceRGB /BitsPerComponent 8 " +
            "/Width ${page.width} /Height ${page.height} /Filter /DCTDecode /Length ${id+3} 0 R >>\nstream\n")
        val length = page.open().use { it.copyTo(output) }
        require(length > 0)
        emit("\nendstream\nendobj\n")
        begin()
        emit("$length\nendobj\n")
    }
    val start = output.offset
    val size = offsets.size + 1
    emit("xref\n0 $size\n0000000000 65535 f \n")
    offsets.forEach { emit(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
    emit("trailer\n<< /Size $size /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n")
}
