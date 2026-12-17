package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ClientDirectoryTest {
    @Test fun selectionSurvivesReloadAndFollowsAddressEdits() {
        val one = Client("Test", "one@example.com")
        val two = Client("Second", "two@example.com")
        val three = Client("Third", "three@example.com")
        val directory = ClientDirectory().save(one)
        assertEquals(one, directory.selected)
        val many = directory.save(two).save(three)
        assertNull(many.selected)
        val used = ClientDirectory.decode(many.select(two.id).encode())
        assertEquals(two, used.selected)
        assertEquals("new@example.com", used.save(two.copy(email = "new@example.com")).selected?.email)
        assertEquals(one, ClientDirectory.decode(used.select(one.id).encode()).selected)
        assertNull(used.delete(two.id).selected)
        assertNull(used.delete(two.id).selectedId)
    }

    @Test fun keepsLastRecipientOnUpgradeAndRejectsUnknownSelection() {
        val old = """{"clients":[{"name":"A","email":"a@example.com","id":"a"},
            {"name":"B","email":"b@example.com","id":"b"}],"lastId":"b"}"""
        val directory = ClientDirectory.decode(old)
        assertEquals("b", directory.selected?.id)
        assertThrows(IllegalArgumentException::class.java) { directory.select("unknown") }
    }

    @Test fun extractsOnlyAddressesFromOldPresets() {
        val contacts = presetContacts(mapOf(
            "Demo" to """{"recipient":"test@example.com","comment":"private","category":"Fuel"}""",
            "Empty" to """{"recipient":" "}""", "Broken" to "{"
        ))
        assertEquals("Demo", contacts.single().name)
        assertEquals("test@example.com", contacts.single().email)
    }

    @Test fun addEditReloadAndDeleteById() {
        val one = Client(" Zoo ", " zoo@example.com ")
        val two = Client("abc", "office@example.com")
        val saved = ClientDirectory.decode(null).save(one).save(two)
        assertEquals(listOf("abc", "Zoo"), saved.clients.map { it.name })
        assertEquals("zoo@example.com", saved.clients.last().email)
        val edited = one.copy(name = two.name, email = "other@example.com")
        val reloaded = ClientDirectory.decode(saved.save(edited).encode())
        assertEquals(2, reloaded.clients.size)
        assertEquals(edited, reloaded.clients.single { it.id == one.id })
        assertEquals(listOf(two), reloaded.delete(one.id).clients)
    }

    @Test fun rejectsBlankContactFields() {
        assertThrows(IllegalArgumentException::class.java) { ClientDirectory().save(Client("  ", "a@example.com")) }
        assertThrows(IllegalArgumentException::class.java) { ClientDirectory().save(Client("Example", "  ")) }
    }
}
