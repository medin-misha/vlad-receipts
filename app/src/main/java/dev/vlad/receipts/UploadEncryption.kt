package dev.vlad.receipts

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import com.google.crypto.tink.subtle.Hkdf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64

/** A public directory identifier and an independent encryption key, never persisted together. */
internal class UploadEncryption(material: ByteArray) {
    companion object {
        fun from(credentials: Credentials): UploadEncryption {
            require(credentials.valid())
            // valid() permits printable ASCII only, so NUL separates fields unambiguously.
            val input = listOf(credentials.device, credentials.clientId, credentials.secret)
                .joinToString("\u0000").toByteArray()
            return try { UploadEncryption(input) } finally { input.fill(0) }
        }
    }

    private fun derive(input: ByteArray, purpose: String) = Hkdf.computeHkdf(
        "HmacSha256", input, "receipts/ingest/v1".toByteArray(), purpose.toByteArray(), 32
    )

    val scope: String = Base64.getUrlEncoder().withoutPadding().encodeToString(derive(material, "directory"))
    private val cipher = AesGcmHkdfStreaming(derive(material, "encryption"), "HmacSha256", 32, 65536, 0)

    fun encryptedSize(size: Long) = cipher.expectedCiphertextSize(size)

    fun write(file: File, context: String, block: (OutputStream) -> Unit) {
        file.outputStream().use { raw ->
            // Finalize the last authenticated segment before syncing the still-open file.
            val target = object : FilterOutputStream(raw) {
                override fun close() = flush()
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            }
            cipher.newEncryptingStream(target, context.toByteArray()).use(block)
            raw.fd.sync()
        }
    }

    fun <T> read(file: File, context: String, block: (InputStream) -> T): T =
        file.inputStream().use { raw ->
            cipher.newDecryptingStream(raw, context.toByteArray()).use(block)
        }
}

/** Authenticated filenames are relative to the group, independent of batch splits and retries. */
internal class UploadDirectory(val dir: File, private val encryption: UploadEncryption) {
    val group get() = dir.name

    fun write(name: String, block: (OutputStream) -> Unit) =
        encryption.write(File(dir, name), "part/$group/$name", block)

    fun <T> read(name: String, block: (InputStream) -> T): T =
        encryption.read(File(dir, name), "part/$group/$name", block)

    fun body(file: UploadFile): RequestBody {
        val path = File(dir, file.path)
        if (!path.isFile || path.length() != encryption.encryptedSize(file.size))
            throw ApiFailure(R.string.api_file_missing)
        return object : RequestBody() {
            override fun contentType() = file.type.toMediaType()
            override fun contentLength() = file.size
            override fun writeTo(sink: BufferedSink) {
                read(file.path) { input ->
                    val buffer = ByteArray(65536)
                    var remaining = file.size
                    while (true) {
                        val count = try {
                            input.read(buffer)
                        } catch (_: IOException) {
                            throw ApiFailure(R.string.api_file_missing)
                        }
                        if (count < 0) break
                        remaining -= count
                        sink.write(buffer, 0, count)
                    }
                    if (remaining != 0L) throw ApiFailure(R.string.api_file_missing)
                }
            }
        }
    }
}
