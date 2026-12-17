package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ClientDirectoryTest {
    @Test fun suggestsOnlyOrLastUsedClientAndFollowsAddressEdits() {
        val one = Client("Test", "one@example.com")
        val two = Client("Second", "two@example.com")
        val three = Client("Third", "three@example.com")
        val directory = ClientDirectory().save(one)
        assertEquals(one, directory.suggested)
        val many = directory.save(two).save(three)
        assertNull(many.suggested)
        val used = ClientDirectory.decode(many.copy(lastId = two.id).encode())
        assertEquals(two, used.suggested)
        assertEquals("new@example.com", used.save(two.copy(email = "new@example.com")).suggested?.email)
        assertNull(used.delete(two.id).suggested)
        assertNull(used.delete(two.id).lastId)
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
