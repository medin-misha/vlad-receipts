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
            store.save(Credentials("ctl_dev_new", "new-id", "new-secret"))
            assertThrows(ApiFailure::class.java) { store.api(first) }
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
            val files = app.contentResolver.stage(dir, pages)
            assertEquals(listOf("application/pdf", "image/jpeg"), files.map { it.type })
            val pdf = ParcelFileDescriptor.open(File(dir, files.first().path), ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(pdf).use { renderer ->
                assertEquals(2, renderer.pageCount)
                val first = renderer.openPage(0).use { it.width }
                val second = renderer.openPage(1).use { it.width }
                assertTrue(first < second)
            }
            assertTrue(File(dir, "page-2.jpg").readBytes().contentEquals(File(dir, files.last().path).readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }
}
