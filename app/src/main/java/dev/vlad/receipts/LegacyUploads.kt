package dev.vlad.receipts

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** Old manifests have random session IDs. Only the currently saved ID has recoverable credentials. */
internal fun migrateUploads(base: File, account: String?, outbox: Outbox?, wrap: (ByteArray) -> ByteArray) {
    val old = File(base, "uploads")
    if (!old.exists()) return
    val gson = Gson()
    for (dir in checkNotNull(old.listFiles())) {
        check(dir.isDirectory)
        val manifest = File(dir, "batches.json")
        val rows = if (manifest.isFile) {
            gson.fromJson(manifest.readText(), Array<PendingBatch>::class.java).toList()
        } else emptyList()
        val (owned, unknown) = rows.partition { account != null && it.account == account }
        if (owned.isNotEmpty()) checkNotNull(outbox).importLegacy(dir, owned)
        // Never attribute another session's data to whoever next enters credentials.
        // Preserve unassignable records encrypted separately, outside all active queues.
        if (owned.isEmpty() || unknown.isNotEmpty()) {
            quarantine(dir, File(base, "uploads-unassigned"), unknown.takeIf { owned.isNotEmpty() }, wrap)
        }
        check(dir.deleteRecursively())
    }
    check(old.delete())
}

private fun quarantine(source: File, root: File, subset: List<PendingBatch>?, wrap: (ByteArray) -> ByteArray) {
    val dest = File(root, source.name)
    if (dest.isDirectory) return
    val temp = File(root, "${source.name}.tmp")
    check(temp.isDirectory || temp.mkdirs())
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val encryption = try {
        File(temp, "key").outputStream().use { out ->
            out.write(wrap(key))
            out.fd.sync()
        }
        UploadEncryption(key)
    } finally {
        key.fill(0)
    }
    val paths = subset?.flatMap { row -> row.files.map { it.path } }?.toSet()
    for (file in checkNotNull(source.listFiles())) {
        if (paths != null && file.name != "batches.json" && file.name !in paths) continue
        encryption.write(File(temp, "${file.name}.enc"), "legacy/${source.name}/${file.name}") { out ->
            if (subset != null && file.name == "batches.json") out.write(Gson().toJson(subset).toByteArray())
            else file.inputStream().use { it.copyTo(out) }
        }
    }
    Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
}
