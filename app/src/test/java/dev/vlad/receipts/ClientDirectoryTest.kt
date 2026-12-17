package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ClientDirectoryTest {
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
