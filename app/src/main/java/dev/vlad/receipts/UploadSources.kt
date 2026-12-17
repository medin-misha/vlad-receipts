package dev.vlad.receipts

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

internal data class SourceFile(val uri: Uri, val name: String, val type: String, val joinPrevious: Boolean = false)

internal val supportedTypes = mapOf(
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "pdf" to "application/pdf",
    "zip" to "application/zip", "heic" to "image/heic", "heif" to "image/heif"
)

internal fun ContentResolver.source(uri: Uri): SourceFile {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "document"
    val type = supportedTypes[name.substringAfterLast('.').lowercase()] ?: getType(uri)
    if (type !in supportedTypes.values) throw ApiFailure(R.string.api_unsupported)
    return SourceFile(uri, name, checkNotNull(type))
}

private class BoundedOutput(output: OutputStream) : FilterOutputStream(output) {
    var size = 0L
        private set
    override fun write(b: Int) {
        if (++size > FILE_LIMIT) throw ApiFailure(R.string.api_size)
        out.write(b)
    }
    override fun write(b: ByteArray, off: Int, len: Int) {
        size += len
        if (size > FILE_LIMIT) throw ApiFailure(R.string.api_size)
        out.write(b, off, len)
    }
}

// Inspect the decrypted stream without creating a plaintext ZIP on disk.
internal fun UploadDirectory.checkArchive(path: String) = read(path) { input ->
    ZipInputStream(input.buffered()).use { zip ->
        var count = 0
        var total = 0L
        val buffer = ByteArray(16384)
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory) {
                if (++count > COUNT_LIMIT) throw ApiFailure(R.string.api_size)
                if (entry.name.substringAfterLast('.').lowercase() !in setOf("jpg", "jpeg", "png", "pdf"))
                    throw ApiFailure(R.string.api_unsupported)
            }
            var size = 0L
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                size += n
                total += n
                if (size > FILE_LIMIT || total > REQUEST_LIMIT) throw ApiFailure(R.string.api_size)
            }
            if (!entry.isDirectory && size == 0L) throw ApiFailure(R.string.api_size)
        }
        if (count == 0) throw ApiFailure(R.string.api_unsupported)
    }
}

internal fun ContentResolver.stage(dir: UploadDirectory, sources: List<SourceFile>): List<UploadFile> {
    val groups = mutableListOf<MutableList<SourceFile>>()
    sources.forEach {
        if (!it.joinPrevious) groups.add(mutableListOf())
        groups.last().add(it)
    }
    return groups.mapIndexed { index, pages ->
        val source = pages.first()
        val path = "part-$index"
        val type = when {
            pages.size > 1 -> "application/pdf"
            source.type in setOf("image/heic", "image/heif") -> "image/jpeg"
            else -> source.type
        }
        val stem = source.name.substringBeforeLast('.').replace(Regex("""[^\p{L}\p{N} ._-]"""), "_")
            .take(120).ifBlank { "document" }
        val extension = supportedTypes.entries.first { it.value == type }.key
        val name = "${index + 1}-$stem.$extension"
        var size = 0L
        dir.write(path) { stream ->
            val output = BoundedOutput(stream.buffered())
            when {
                pages.size > 1 -> {
                    val images = pages.map {
                        require(it.type == "image/jpeg")
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        checkNotNull(openInputStream(it.uri)).use { input -> BitmapFactory.decodeStream(input, null, bounds) }
                        JpegPage(bounds.outWidth, bounds.outHeight) { checkNotNull(openInputStream(it.uri)) }
                    }
                    writePages(images, output)
                }
                source.type != type -> {
                    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, source.uri)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val longest = maxOf(info.size.width, info.size.height)
                        if (longest > 4096) decoder.setTargetSize(info.size.width * 4096 / longest,
                            info.size.height * 4096 / longest)
                    }
                    try {
                        check(image.compress(Bitmap.CompressFormat.JPEG, 95, output))
                    } finally {
                        image.recycle()
                    }
                }
                else -> checkNotNull(openInputStream(source.uri)).use { it.copyTo(output) }
            }
            output.flush()
            size = output.size
        }
        if (type == "application/zip") dir.checkArchive(path)
        UploadFile(path, name, type, size)
    }
}
