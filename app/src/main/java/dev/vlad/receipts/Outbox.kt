package dev.vlad.receipts

import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** One atomic manifest per submission. On 413 both children replace their parent together. */
internal class Outbox(private val root: File) {
    companion object {
        private val lock = Any()
        val changes = MutableStateFlow(0L)
    }

    private val gson = Gson()
    private fun manifest(dir: File) = File(dir, "batches.json")

    fun prepare(account: String, client: ServerClient, kind: DocumentKind, note: String,
                copy: (File) -> List<UploadFile>): List<PendingBatch> {
        val dir = File(root, UUID.randomUUID().toString())
        check(dir.mkdirs())
        try {
            val files = copy(dir)
            val parts = PendingBatch(account, client, files, kind, note, dir.name).partition(dir)
            synchronized(lock) { write(dir, parts) }
            return parts
        } catch (e: Throwable) {
            if (!manifest(dir).exists()) dir.deleteRecursively()
            throw e
        }
    }

    private fun write(dir: File, batches: List<PendingBatch>) {
        val temp = File(dir, "batches.tmp")
        temp.outputStream().use {
            it.write(gson.toJson(batches).toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), manifest(dir).toPath(), StandardCopyOption.ATOMIC_MOVE)
        changes.update { it + 1 }
    }

    private fun read(dir: File) = gson.fromJson(manifest(dir).readText(), Array<PendingBatch>::class.java).toList()

    fun all(): List<PendingBatch> = synchronized(lock) {
        root.listFiles().orEmpty().filter { manifest(it).isFile }.flatMap { dir ->
            read(dir).also { rows ->
                // Recover a process death between recording the receipt and removing copies.
                rows.filter { it.result != null }.forEach { cleanup(dir, it) }
            }
        }.sortedByDescending { it.time }
    }

    private fun cleanup(dir: File, batch: PendingBatch) {
        batch.files.forEach { File(dir, it.path).delete() }
    }

    fun directory(batch: PendingBatch) = File(root, batch.group)

    fun find(group: String, id: String) = synchronized(lock) {
        read(File(root, group)).find { it.id == id }
    }

    fun replace(batch: PendingBatch, replacements: List<PendingBatch>) = synchronized(lock) {
        val dir = directory(batch)
        val rows = read(dir)
        check(rows.contains(batch))
        write(dir, rows.flatMap { if (it.id == batch.id) replacements else listOf(it) })
        if (replacements.singleOrNull()?.result != null) cleanup(dir, batch)
    }
}
