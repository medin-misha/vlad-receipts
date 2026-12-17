package dev.vlad.receipts

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GmailIntentTest {
    @Test fun draftTargetsOnlyGmailWithOneReadOnlyAttachment() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "mail").apply { mkdirs() }
        val file = File.createTempFile("test", ".zip", directory)
        try {
            file.writeText("test")
            val series = ReceiptSeries.start(false, "Demo")
            val client = Client("Demo client", "test@example.com")
            val fields = MailFields(client, "Demo type", "other@example.com")
            val intent = gmailIntent(app, series, fields, file, 1, 2)
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals("com.google.android.gm", intent.`package`)
            assertEquals("application/zip", intent.type)
            assertEquals("other@example.com", intent.getStringArrayExtra(Intent.EXTRA_EMAIL)!!.single())
            assertEquals("test@example.com", client.email)
            assertTrue(intent.getStringExtra(Intent.EXTRA_TEXT)!!.contains(fields.client.name))
            assertTrue(intent.getStringExtra(Intent.EXTRA_TEXT)!!.contains(fields.receiptType))
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            val uri = intent.clipData!!.getItemAt(0).uri
            assertEquals("content", uri.scheme)
            @Suppress("DEPRECATION")
            assertEquals(uri, intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals("test", app.contentResolver.openInputStream(uri)!!.reader().use { it.readText() })
            assertThrows(IllegalArgumentException::class.java) {
                gmailIntent(app, series, fields, File(app.cacheDir, "private.zip"), 1, 1)
            }
        } finally {
            file.delete()
        }
    }
}
