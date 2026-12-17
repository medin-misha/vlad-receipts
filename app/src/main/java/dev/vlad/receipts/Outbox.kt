package dev.vlad.receipts

import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** One atomic manifest per submission. On 413 both children replace their parent together. */
internal class Outbox(base: File, private val account: String, private val encryption: UploadEncryption) {
    companion object {
        private val lock = Any()
        val changes = MutableStateFlow(0L)
    }

    private val root = File(base, encryption.scope)
    private val gson = Gson()
    private fun manifest(dir: File) = File(dir, "batches.enc")

    fun prepare(client: ServerClient, kind: DocumentKind, note: String,
                copy: (UploadDirectory) -> List<UploadFile>): List<PendingBatch> {
        val dir = File(root, UUID.randomUUID().toString())
        check(dir.mkdirs())
        try {
            val files = UploadDirectory(dir, encryption)
            val parts = PendingBatch(account, client, copy(files), kind, note, dir.name).partition(files)
            synchronized(lock) { write(dir, parts) }
            return parts
        } catch (e: Throwable) {
            if (!manifest(dir).exists()) dir.deleteRecursively()
            throw e
        }
    }

    private fun write(dir: File, batches: List<PendingBatch>) {
        require(batches.all { it.account == account && it.group == dir.name })
        val temp = File(dir, "batches.tmp")
        encryption.write(temp, "manifest/${dir.name}") { it.write(gson.toJson(batches).toByteArray()) }
        Files.move(temp.toPath(), manifest(dir).toPath(), StandardCopyOption.ATOMIC_MOVE)
        changes.update { it + 1 }
    }

    private fun read(dir: File): List<PendingBatch> {
        val json = encryption.read(manifest(dir), "manifest/${dir.name}") { it.bufferedReader().readText() }
        return gson.fromJson(json, Array<PendingBatch>::class.java).map { batch ->
            require(batch.group == dir.name)
            // Only the original credential triple can authenticate this record. A new
            // session with that triple may see it, but must explicitly resume pending work.
            if (batch.account == account) batch
            else batch.copy(account = account, stopped = batch.result == null)
        }
    }

    fun all(): List<PendingBatch> = synchronized(lock) {
        root.listFiles().orEmpty().filter { manifest(it).isFile }.flatMap { dir ->
            read(dir).also { rows ->
                rows.filter { it.result != null }.forEach { cleanup(dir, it) }
            }
        }.sortedByDescending { it.time }
    }

    private fun cleanup(dir: File, batch: PendingBatch) {
        batch.files.forEach { File(dir, it.path).delete() }
    }

    fun directory(batch: PendingBatch): UploadDirectory {
        require(batch.account == account)
        return UploadDirectory(File(root, batch.group), encryption)
    }

    fun find(group: String, id: String) = synchronized(lock) {
        val dir = File(root, group)
        if (!manifest(dir).isFile) null else read(dir).find { it.id == id }
    }

    fun replace(batch: PendingBatch, replacements: List<PendingBatch>) = synchronized(lock) {
        val dir = directory(batch).dir
        val rows = read(dir)
        check(rows.contains(batch))
        write(dir, rows.flatMap { if (it.id == batch.id) replacements else listOf(it) })
        if (replacements.singleOrNull()?.result != null) cleanup(dir, batch)
    }

    /** Publish only after all referenced files have been encrypted. Safe to repeat after process death. */
    fun importLegacy(source: File, rows: List<PendingBatch>) = synchronized(lock) {
        require(rows.isNotEmpty() && rows.all { it.account == account && it.group == source.name })
        val part = Regex("part-[0-9]+")
        require(rows.all { row -> row.files.all { part.matches(it.path) } })
        val dir = File(root, source.name)
        if (manifest(dir).exists()) {
            read(dir)
            return@synchronized
        }
        check(dir.isDirectory || dir.mkdirs())
        val target = UploadDirectory(dir, encryption)
        for (row in rows.filter { it.result == null }) {
            for (file in row.files) {
                val original = File(source, file.path)
                if (original.isFile) target.write(file.path) { out ->
                    original.inputStream().use { it.copyTo(out) }
                }
            }
        }
        write(dir, rows)
    }
}
