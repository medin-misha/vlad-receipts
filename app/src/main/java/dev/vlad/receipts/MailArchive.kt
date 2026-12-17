package dev.vlad.receipts

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class MailFields(client: Client, type: String, recipient: String = client.email) {
    // The draft, including every ZIP part, uses a snapshot independent of the address book.
    val client = client.copy(email = recipient.trim())
    val receiptType = type.trim()
    init {
        require(this.client.email.isNotEmpty())
        require(receiptType.isNotEmpty())
    }
}

internal data class MailReceipt(
    val id: String, val name: String, val saved: Long, val bytes: Long, val isPhoto: Boolean,
    val open: () -> InputStream
) {
    fun path(position: Int) = "receipts/" + position.toString().padStart(3, '0') + if (isPhoto) ".jpg" else ".pdf"
}

internal class AttachmentTooLarge : IOException()

private const val MAX_ZIP_BYTES = 20_000_000L

// Leave room for deflate blocks, the ZIP directory, labels and JSON (including escaped text).
internal fun mailParts(items: List<MailReceipt>): List<List<MailReceipt>> {
    require(items.isNotEmpty())
    val parts = mutableListOf<List<MailReceipt>>()
    var start = 0
    val capacity = MAX_ZIP_BYTES - 32_000 - items.size * 64L // Each part includes the entire link index.
    var remaining = capacity
    items.forEachIndexed { index, item ->
        if (item.bytes <= 0) throw IOException()
        if (item.bytes > capacity - 2_000) throw AttachmentTooLarge()
        val cost = item.bytes + 2_000
        if (cost > remaining) {
            parts.add(items.subList(start, index))
            start = index
            remaining = capacity
        }
        remaining -= cost
    }
    parts.add(items.subList(start, items.size))
    return parts
}

internal data class MailBatch(
    val id: String, val title: String, val created: Long, val items: List<MailReceipt>
) {
    suspend fun export(directory: File, fields: MailFields): List<File> {
        val parts = mailParts(items)
        val exportId = UUID.randomUUID().toString()
        val now = Instant.now()
        val links = JsonArray()
        parts.forEachIndexed { index, part ->
            part.forEach { item ->
                val path = item.path(links.size() + 1)
                links.add(JsonObject().apply {
                    addProperty("part", index + 1)
                    addProperty("href", path)
                })
            }
        }
        directory.mkdirs()
        val expiry = now.minusSeconds(24 * 3600).toEpochMilli()
        directory.listFiles()?.filter { it.name.startsWith("receipts_") && it.extension == "zip" &&
            it.lastModified() < expiry }?.forEach { it.delete() }

        val files = mutableListOf<File>()
        var position = 0
        try {
            parts.forEachIndexed { index, part ->
                val file = File(directory, "receipts_${exportId}_${index + 1}-of-${parts.size}.zip")
                files.add(file)
                val receipts = JsonArray()
                ZipOutputStream(file.outputStream().buffered()).use { zip ->
                    zip.setLevel(0) // JPEG data is already compressed.
                    for (item in part) {
                        currentCoroutineContext().ensureActive()
                        val path = item.path(++position)
                        zip.putNextEntry(ZipEntry(path))
                        val digest = MessageDigest.getInstance("SHA-256")
                        val copied = DigestInputStream(item.open(), digest).use { it.copyTo(zip) }
                        if (copied != item.bytes) throw IOException()
                        zip.closeEntry()
                        receipts.add(JsonObject().apply {
                            addProperty("id", item.id)
                            addProperty("position", position)
                            addProperty("name", item.name)
                            addProperty("file", path)
                            addProperty("saved_at", Instant.ofEpochMilli(item.saved).toString())
                            addProperty("size_bytes", copied)
                            addProperty("sha256", digest.digest().joinToString("") { "%02x".format(it) })
                        })
                    }
                    val metadata = JsonObject().apply {
                        addProperty("schema_version", 2)
                        addProperty("export_id", exportId)
                        addProperty("exported_at", now.toString())
                        add("batch", JsonObject().apply {
                            addProperty("id", id)
                            addProperty("name", title)
                            addProperty("created_at", Instant.ofEpochMilli(created).toString())
                            addProperty("receipt_count", items.size)
                        })
                        add("part", JsonObject().apply {
                            addProperty("number", index + 1)
                            addProperty("total", parts.size)
                        })
                        add("client", JsonObject().apply {
                            addProperty("name", fields.client.name)
                            addProperty("email", fields.client.email)
                        })
                        addProperty("receipt_type", fields.receiptType)
                        add("receipt_links", links)
                        add("receipts", receipts)
                    }
                    zip.putNextEntry(ZipEntry("metadata.json"))
                    zip.write(metadata.toString().toByteArray())
                    zip.closeEntry()
                }
                if (file.length() > MAX_ZIP_BYTES) throw AttachmentTooLarge()
            }
            return files
        } catch (failure: Exception) {
            files.forEach { it.delete() }
            throw failure
        }
    }
}
