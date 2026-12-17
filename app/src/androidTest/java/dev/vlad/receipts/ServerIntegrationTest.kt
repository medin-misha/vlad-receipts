package dev.vlad.receipts

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ServerIntegrationTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun encryptedCredentialsAndRotation() {
        val name = "test-${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = File(app.cacheDir, name)
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences(name, mode)
        }
        try {
            val store = ServerStore(isolated)
            val auth = Credentials("ctl_dev_example", "example-id", "example-secret")
            store.save(auth)
            val first = checkNotNull(store.account)
            val saved = app.getSharedPreferences(name, Context.MODE_PRIVATE).all.values.joinToString()
            for (field in listOf(auth.device, auth.clientId, auth.secret)) {
                assertFalse(saved.contains(field))
                assertEquals("", ServerStore(isolated).api(first).safe(field))
            }
            val client = ServerClient(12, "Example", "00012", "EX")
            store.cacheClients(first, listOf(client))
            store.selectedClientId = client.id
            val batch = store.outbox(first).prepare(client, DocumentKind.Receipt, "sample note") { dir ->
                dir.write("part-0") { it.write(byteArrayOf(1, 2, 3)) }
                listOf(UploadFile("part-0", "test.jpg", "image/jpeg", 3))
            }.single()
            assertEquals(batch, ServerStore(isolated).outbox(first).all().single())
            store.save(Credentials("ctl_dev_new", "new-id", "new-secret"))
            assertEquals(0L, store.selectedClientId)
            assertTrue(store.cached().isEmpty())
            assertThrows(ApiFailure::class.java) { store.cacheClients(first, listOf(client)) }
            assertThrows(ApiFailure::class.java) { store.api(first) }
            assertThrows(ApiFailure::class.java) { store.outbox(first) }
            assertTrue(store.outbox(checkNotNull(store.account)).all().isEmpty())
            store.save(auth)
            val restored = store.outbox(checkNotNull(store.account)).all().single()
            assertEquals(batch.id, restored.id)
            assertTrue(restored.stopped)
        } finally {
            isolated.noBackupFilesDir.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun serverSelectionSurvivesRestartAndClearsWhenAccessIsLost() {
        val name = "test-${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = File(app.cacheDir, name)
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences(name, mode)
        }
        try {
            val store = ServerStore(isolated)
            store.save(Credentials("ctl_dev_example", "example-id", "example-secret"))
            val account = checkNotNull(store.account)
            val first = ServerClient(12, "Example", "00012", "EX")
            val second = ServerClient(34, "Example", "00034", "EX")
            store.cacheClients(account, listOf(first, second))
            store.selectedClientId = second.id
            val reopened = ServerStore(isolated)
            assertEquals(second.id, reopened.selectedClientId)
            reopened.cacheClients(account, listOf(second.copy(name = "Renamed"), first))
            assertEquals("Renamed", reopened.cached().single { it.id == reopened.selectedClientId }.name)
            reopened.cacheClients(account, listOf(first))
            assertEquals(0L, store.selectedClientId)
            reopened.cacheClients(account, listOf(first, second))
            assertEquals(0L, store.selectedClientId)
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun separateFilesAndOneOrderedPdf() {
        val dir = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val pages = List(3) { index ->
                val image = Bitmap.createBitmap(100 + index * 20, 200, Bitmap.Config.ARGB_8888)
                val file = File(dir, "page-$index.jpg")
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                image.recycle()
                SourceFile(Uri.fromFile(file), file.name, "image/jpeg", joinPrevious = index == 1)
            }
            val encrypted = UploadDirectory(dir, UploadEncryption.from(Credentials("ctl_dev_sample", "id", "secret")))
            val files = app.contentResolver.stage(encrypted, pages)
            assertEquals(listOf("application/pdf", "image/jpeg"), files.map { it.type })
            val decoded = File(dir, "preview.pdf")
            encrypted.read(files.first().path) { input -> decoded.outputStream().use { input.copyTo(it) } }
            val pdf = ParcelFileDescriptor.open(decoded, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(pdf).use { renderer ->
                assertEquals(2, renderer.pageCount)
                val first = renderer.openPage(0).use { it.width }
                val second = renderer.openPage(1).use { it.width }
                assertTrue(first < second)
            }
            val original = File(dir, "page-2.jpg").readBytes()
            assertFalse(original.contentEquals(File(dir, files.last().path).readBytes()))
            assertArrayEquals(original, encrypted.read(files.last().path) { it.readBytes() })
        } finally {
            dir.deleteRecursively()
        }
    }
}
