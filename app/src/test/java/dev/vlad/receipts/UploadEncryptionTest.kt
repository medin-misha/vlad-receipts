package dev.vlad.receipts

import com.google.gson.Gson
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UploadEncryptionTest {
    @get:Rule val folder = TemporaryFolder()
    private val auth = Credentials("ctl_dev_one", "ab", "cdef")
    private val client = ServerClient(12, "Fictional client", "", "")
    private val payload = "Fictional receipt data".repeat(9000).toByteArray()

    private fun queue(credentials: Credentials = auth, session: String = "current") =
        Outbox(File(folder.root, "uploads-v2"), session, UploadEncryption.from(credentials))

    private fun create() = queue().prepare(client, DocumentKind.Invoice, "private note") { dir ->
        dir.write("part-0") { it.write(payload) }
        listOf(UploadFile("part-0", "fictional.pdf", "application/pdf", payload.size.toLong()))
    }.single()

    private fun assertEncrypted() {
        val fields = listOf(client.name, "private note", "fictional.pdf", "Fictional receipt data",
            "confidential result", "ctl_dev_one", "previous owner")
        folder.root.walkTopDown().filter { it.isFile }.forEach { file ->
            val bytes = file.readText(Charsets.ISO_8859_1)
            assertFalse(file.name, fields.any { bytes.contains(it) })
        }
    }

    @Test fun changingAnyCredentialIsolatesHistoryAndQueuedBytes() {
        val pending = create()
        val sent = create()
        val report = BatchReport(UUID.randomUUID().toString(), sent.id, "complete", true, 1,
            listOf(ReportItem("fictional.pdf", "created", "confidential result", "done", emptyList())),
            emptyMap(), "")
        queue().replace(sent, listOf(sent.copy(result = report)))
        assertEncrypted()
        assertEquals(report, queue().find(sent.group, sent.id)?.result)
        val dir = queue().directory(pending)
        assertArrayEquals(payload, dir.read("part-0") { it.readBytes() })
        val body = dir.body(pending.files.single())
        val sink = Buffer()
        body.writeTo(sink)
        assertEquals(payload.size.toLong(), body.contentLength())
        assertArrayEquals(payload, sink.readByteArray())
        for (different in listOf(
            Credentials("ctl_dev_two", "ab", "cdef"), Credentials(auth.device, "xy", "cdef"),
            Credentials(auth.device, "ab", "xyz"), Credentials(auth.device, "abc", "def")
        )) {
            val other = queue(different, "new")
            assertTrue(other.all().isEmpty())
            assertNull(other.find(pending.group, pending.id))
            assertFalse(pending.copy(stopped = true).canRetryFor("new", client))
            assertThrows(IllegalArgumentException::class.java) { other.directory(pending) }
            val key = UploadEncryption.from(different)
            assertThrows(IOException::class.java) {
                UploadDirectory(dir.dir, key).read("part-0") { it.readBytes() }
            }
            assertThrows(IOException::class.java) {
                key.read(File(dir.dir, "batches.enc"), "manifest/${pending.group}") { it.readBytes() }
            }
        }
        val returned = queue(session = "returned")
        val paused = returned.all().single { it.id == pending.id }
        assertTrue(paused.stopped)
        assertTrue(paused.canRetryFor("returned", client))
        assertFalse(paused.canRetryFor("returned", client.copy(name = "Another company")))
        assertEquals(report, returned.find(sent.group, sent.id)?.result)
        returned.replace(paused, listOf(paused.copy(stopped = false)))
        assertFalse(queue(session = "returned").find(pending.group, pending.id)!!.stopped)
    }

    @Test fun validatesZipContentsDirectlyFromEncryptedStorage() {
        val dir = queue().directory(create())
        fun archive(entry: String) {
            dir.write("part-1") { stream ->
                val zip = ZipOutputStream(stream)
                zip.putNextEntry(ZipEntry(entry))
                zip.write(payload)
                zip.closeEntry()
                zip.finish()
            }
        }
        archive("fictional.pdf")
        dir.checkArchive("part-1")
        assertEncrypted()
        archive("unexpected.txt")
        assertThrows(ApiFailure::class.java) { dir.checkArchive("part-1") }
    }

    @Test fun swappedPartsAndAlteredManifestsFailAuthentication() {
        val first = create()
        val second = create()
        val dir = queue().directory(first)
        val part = File(dir.dir, "part-0")
        val other = File(queue().directory(second).dir, "part-0")
        assertFalse(part.readBytes().contentEquals(other.readBytes()))
        other.copyTo(part, overwrite = true)
        assertThrows(ApiFailure::class.java) { first.body(dir).writeTo(Buffer()) }
        val manifest = File(dir.dir, "batches.enc")
        val bytes = manifest.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        manifest.writeBytes(bytes)
        assertThrows(IOException::class.java) { queue().find(first.group, first.id) }
    }

    @Test fun migrationResumesAndNeverAssignsAnotherOwnersFilesToTheActiveSession() {
        val source = folder.newFolder("uploads", UUID.randomUUID().toString())
        fun legacy(account: String, path: String, note: String): PendingBatch {
            File(source, path).writeBytes(payload)
            return PendingBatch(account, client, listOf(UploadFile(path, "fictional.pdf",
                "application/pdf", payload.size.toLong())), DocumentKind.Receipt, note, source.name)
        }
        val own = legacy("current", "part-0", "private note")
        val foreign = legacy("previous", "part-1", "previous owner")
        File(source, "batches.json").writeText(Gson().toJson(listOf(own, foreign)))
        assertThrows(IOException::class.java) {
            migrateUploads(folder.root, "current", queue()) { throw IOException("Interrupted") }
        }
        assertTrue(source.isDirectory)
        migrateUploads(folder.root, "current", queue()) { byteArrayOf(1, 2, 3) }
        assertFalse(source.exists())
        assertTrue(File(folder.root, "uploads-unassigned/${source.name}/part-1.enc").isFile)
        assertFalse(File(folder.root, "uploads-unassigned/${source.name}/part-0.enc").exists())
        assertEncrypted()
        assertEquals(listOf(own), queue().all())
        assertNull(queue().find(own.group, foreign.id))
        val dir = queue().directory(own)
        assertFalse(File(dir.dir, "part-1").exists())
        assertArrayEquals(payload, dir.read("part-0") { it.readBytes() })
    }
}
