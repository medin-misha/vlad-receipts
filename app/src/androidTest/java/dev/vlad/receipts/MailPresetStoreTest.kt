package dev.vlad.receipts

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class MailPresetStoreTest {
    @Test fun savesAllFieldsAndSupportsIndependentEditsReplacementAndDeletion() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "test-presets-${UUID.randomUUID()}"
        fun store() = MailPresetStore(app.getSharedPreferences(file, Context.MODE_PRIVATE))
        val fields = MailFields("demo@example.com", "Demo", "042", "Project", "Travel", "A\nB")
        try {
            store().save("  Example  ", fields)
            val draft = store().list().getValue("Example")
            assertEquals(fields, draft)
            val edited = draft.copy(category = "Fuel")
            store().save("Second", edited)
            assertEquals(fields, store().list()["Example"])
            store().save("Example", edited)
            assertEquals(2, store().list().size)
            assertEquals(edited, store().list()["Example"])
            store().delete("Example")
            assertEquals(mapOf("Second" to edited), store().list())
        } finally {
            app.deleteSharedPreferences(file)
        }
    }
}
