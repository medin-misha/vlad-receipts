package dev.vlad.receipts

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MailArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val sample = MailReceipt("one", "../\"Čaj\"", 1000, 3, true) { "abc".byteInputStream() }
    private val batch = MailBatch("batch", "Test", 0, listOf(sample, sample.copy(id = "two", isPhoto = false)))
    private val fields = MailFields(Client("Example", "test@example.com"), "  Test type  ")

    @Test fun requiresReceiptType() {
        assertThrows(IllegalArgumentException::class.java) { MailFields(fields.client, " ") }
    }

    @Test fun manualAddressAppliesOnlyToCurrentExport() = runBlocking {
        val directory = ClientDirectory().save(fields.client).select(fields.client.id)
        val client = requireNotNull(directory.selected)
        val draft = MailFields(client, "Fuel", " other@example.com ")
        val json = metadata(batch.export(folder.root, draft).single())
        assertEquals("other@example.com", json["client"].asJsonObject["email"].asString)
        assertEquals(client.name, json["client"].asJsonObject["name"].asString)
        assertEquals("test@example.com", MailFields(requireNotNull(directory.selected), "Fuel").client.email)
        assertThrows(IllegalArgumentException::class.java) { MailFields(client, "Fuel", "  ") }
        Unit
    }

    private fun metadata(file: File) = ZipFile(file).use { zip ->
        zip.getInputStream(zip.getEntry("metadata.json")).reader().use { JsonParser.parseReader(it).asJsonObject }
    }

    @Test fun preservesOriginalsAndLabelsWithoutUsingLabelsAsPaths() = runBlocking {
        val file = batch.export(folder.root, fields).single()
        ZipFile(file).use { zip ->
            assertEquals(listOf("receipts/001.jpg", "receipts/002.pdf", "metadata.json"),
                zip.entries().toList().map { it.name })
            assertEquals("abc", zip.getInputStream(zip.getEntry("receipts/001.jpg")).reader().readText())
        }
        val json = metadata(file)
        assertEquals(2, json["schema_version"].asInt)
        assertEquals("Example", json["client"].asJsonObject["name"].asString)
        assertEquals(fields.client.email, json["client"].asJsonObject["email"].asString)
        assertEquals("Test type", json["receipt_type"].asString)
        assertFalse(json.has("sender"))
        assertFalse(json.has("comment"))
        assertNotNull(Instant.parse(json["exported_at"].asString))
        assertEquals("batch", json["batch"].asJsonObject["id"].asString)
        val items = json["receipts"].asJsonArray
        assertEquals("1970-01-01T00:00:01Z", items[0].asJsonObject["saved_at"].asString)
        assertEquals(listOf("receipts/001.jpg", "receipts/002.pdf"),
            json["receipt_links"].asJsonArray.map { it.asJsonObject["href"].asString })
        assertEquals(sample.name, items[0].asJsonObject["name"].asString)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            items[0].asJsonObject["sha256"].asString)
        assertEquals("two", items[1].asJsonObject["id"].asString)
        assertNotEquals(json["export_id"], metadata(batch.export(folder.root, fields).single())["export_id"])
    }

    @Test fun largeBatchHasIndependentPartsWithSharedIdAndContinuousNumbers() = runBlocking {
        val data = ByteArray(10_000_000)
        val big = batch.copy(items = batch.items.map { it.copy(bytes = data.size.toLong(), open = { data.inputStream() }) })
        val files = big.export(folder.root, fields)
        assertEquals(2, files.size)
        assertTrue(files.all { it.length() <= 20_000_000 })
        val json = files.map(::metadata)
        assertEquals(json[0]["export_id"], json[1]["export_id"])
        assertEquals(json[0]["exported_at"], json[1]["exported_at"])
        assertEquals(json[0]["receipt_links"], json[1]["receipt_links"])
        val links = json[0]["receipt_links"].asJsonArray
        assertEquals(2, links.size())
        for (link in links.map { it.asJsonObject }) {
            ZipFile(files[link["part"].asInt - 1]).use { zip ->
                assertNotNull(zip.getEntry(link["href"].asString))
            }
        }
        assertEquals(2, json[0]["part"].asJsonObject["total"].asInt)
        assertEquals(2, json[1]["part"].asJsonObject["number"].asInt)
        assertEquals("receipts/002.pdf", json[1]["receipts"].asJsonArray.single().asJsonObject["file"].asString)
    }

    @Test fun rejectsOversizeMissingOrChangedFilesWithoutLeavingPartialZip() {
        for (bad in listOf(sample.copy(bytes = 21_000_000), sample.copy(bytes = 5),
            sample.copy(open = { throw IOException() }))) {
            assertThrows(IOException::class.java) {
                runBlocking { batch.copy(items = listOf(sample, bad)).export(folder.root, fields) }
            }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }
}
