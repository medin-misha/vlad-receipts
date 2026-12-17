package dev.vlad.receipts

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class UploadTest {
    @get:Rule val folder = TemporaryFolder()
    private val credentials = Credentials("ctl_dev_example", "test-id", "test-secret")
    private val queue get() = Outbox(folder.root, "account", UploadEncryption.from(credentials))
    private val client = ServerClient(12, "Sample", "0123", "ABC")
    private val server = MockWebServer()
    private val api = IngestApi(credentials, server.url("/v1/"))
    private val serverId = UUID.randomUUID().toString()

    @After fun close() = server.shutdown()

    private fun create(count: Int, bytes: Long = 8, note: String = "účtenka", recipient: ServerClient = client) =
        queue.prepare(recipient, DocumentKind.Invoice, note) { dir ->
            (1..count).map {
                val path = "part-$it"
                dir.write(path) { stream ->
                    val buffer = ByteArray(65536)
                    var left = bytes
                    while (left > 0) {
                        val n = minOf(left, buffer.size.toLong()).toInt()
                        stream.write(buffer, 0, n)
                        left -= n
                    }
                }
                UploadFile(path, "scan-$it.jpg", "image/jpeg", bytes)
            }
        }

    @Test fun uploadUsesTheSelectedServerIdEvenWithIdenticalNames() {
        server.enqueue(MockResponse().setBody("""{"clients":[{"id":12,"name":"Sample","ic":"001"},
            {"id":34,"name":"Sample","ic":"002"}]}"""))
        val selected = api.clients().single { it.matches("002") }
        create(1, recipient = selected.identity())
        val batch = queue.all().single()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"batchId":"$serverId","clientId":34}"""))
        api.upload(batch, queue.directory(batch))
        assertEquals("/v1/clients", server.takeRequest().path)
        assertEquals("/v1/clients/34/batches", server.takeRequest().path)
    }

    @Test fun splitLimitsAndRecovery() {
        val batches = create(201)
        assertEquals(listOf(200, 1), batches.map { it.files.size })
        assertEquals(2, batches.map { it.id }.distinct().size)
        val large = create(4, FILE_LIMIT)
        assertEquals(listOf(3, 1), large.map { it.files.size })
        large.forEach { assertTrue(it.body(queue.directory(it)).contentLength() <= REQUEST_LIMIT) }
        assertThrows(ApiFailure::class.java) { create(1, FILE_LIMIT + 1) }
        assertThrows(IllegalArgumentException::class.java) { create(1, note = "x".repeat(501)) }
        assertEquals(4, queue.all().size)
        val parent = batches.first()
        val children = parent.split()
        queue.replace(parent, children)
        assertNull(queue.find(parent.group, parent.id))
        assertEquals(parent.files, children.flatMap { it.files })
        assertEquals(3, (children + parent).map { it.id }.distinct().size)
        children.forEach { assertEquals(it, queue.find(it.group, it.id)) }
    }

    @Test fun retryRequiresTheOriginalClient() {
        val batch = create(1).single()
        assertFalse(batch.canRetryFor("account", client))
        val failed = batch.copy(stopped = true)
        assertTrue(failed.canRetryFor("account", client.copy(name = "Renamed")))
        assertFalse(failed.canRetryFor("account", client.copy(id = 10)))
        assertFalse(failed.canRetryFor("account", client.copy(ic = "9999")))
    }

    @Test fun replayAfterErrorAndRestart() {
        val batch = create(2).single()
        val dir = queue.directory(batch)
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"message":"Chyba"}"""))
        val failure = assertThrows(ApiFailure::class.java) { api.upload(batch, dir) }
        assertTrue(failure.temporary)
        assertEquals("Chyba", failure.detail)
        val stored = queue.all().single()
        val result = """{"batchId":"$serverId","clientId":12,"clientBatchId":"${stored.id}",
            "replayed":true,"fileCount":2,"items":[{"fileName":"scan-1.jpg","outcome":"duplicate"},
            {"fileName":"scan-2.jpg","outcome":"rejected","reason":"Špatný formát"}]}"""
        server.enqueue(MockResponse().setBody(result))
        val report = api.upload(stored, dir)
        assertEquals("duplicate", report.items.first().outcome)
        assertEquals("Špatný formát", report.items.last().reason)
        val one = server.takeRequest()
        val two = server.takeRequest()
        assertEquals("/v1/clients/12/batches", one.path)
        assertEquals(batch.id, one.getHeader("Idempotency-Key"))
        assertEquals(batch.id, two.getHeader("Idempotency-Key"))
        assertTrue(one.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = one.body.readUtf8()
        assertEquals(body, two.body.readUtf8())
        assertEquals(2, Regex("name=\"files\"").findAll(body).count())
        for (text in listOf("clientBatchId", batch.id, "received", "účtenka")) assertTrue(body.contains(text))
        assertTrue(stored.files.all { File(dir.dir, it.path).exists() })
        queue.replace(stored, listOf(stored.copy(result = report)))
        assertTrue(stored.files.none { File(dir.dir, it.path).exists() })
        assertEquals(report, queue.all().single().result)
    }

    @Test fun onlyMatchingAcknowledgmentCanReleaseFiles() {
        val batch = create(1).single()
        val dir = queue.directory(batch)
        listOf("{}", """{"batchId":"$serverId","clientBatchId":"wrong"}""").forEach {
            server.enqueue(MockResponse().setBody(it))
            assertThrows(ApiFailure::class.java) { api.upload(batch, dir) }
            assertTrue(File(dir.dir, batch.files.single().path).exists())
        }
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"batchId":"$serverId"}"""))
        assertEquals(serverId, api.upload(batch, dir).id)
    }

    @Test fun finishedBatchOfDuplicatesDidNotCreateDocuments() {
        val files = (1..4).joinToString(",") {
            """{"fileName":"sample-$it.pdf","outcome":"duplicate","reason":"Existing document $it"}"""
        }
        server.enqueue(MockResponse().setBody("""{"batchId":"$serverId","finished":true,"fileCount":4,
            "summary":{"pending":0,"extracting":0,"review":0,"done":0,"error":0,"deleted":0},
            "items":[$files]}"""))
        val report = api.status(client.id, serverId)
        assertEquals(BatchOutcomes(0, 4, 0), report.outcomes)
        assertEquals(R.string.api_duplicate, report.stateLabel())
        assertEquals(R.string.api_duplicate, report.copy(finished = false).stateLabel())
        val sparse = report.copy(items = emptyList())
        assertEquals(R.string.api_duplicate, report.copy(finished = false).forHistory(sparse).stateLabel())
        assertEquals("Existing document 1", report.items.first().reason)
        val batch = create(4).single()
        queue.replace(batch, listOf(batch.copy(result = report)))
        assertEquals(R.string.api_duplicate, queue.all().single().result!!.stateLabel())
    }

    @Test fun historyDistinguishesDuplicatesFromMixedBatchesAndErrors() {
        fun history(created: Int, duplicates: Int, rejected: Int): BatchReport {
            server.enqueue(MockResponse().setBody("""[{"batchId":"$serverId","finished":true,
                "fileCount":4,"created":$created,"duplicates":$duplicates,"rejected":$rejected}]"""))
            return api.history(client.id).single()
        }
        val mixed = history(1, 3, 0)
        assertEquals(BatchOutcomes(1, 3, 0), mixed.outcomes)
        assertEquals(R.string.api_done, mixed.stateLabel())
        assertEquals(R.string.api_failed, history(0, 3, 1).stateLabel())
        assertEquals(R.string.api_duplicate, history(0, 4, 0).stateLabel())
        assertEquals(R.string.api_done, history(0, 0, 0).stateLabel())
    }

    @Test fun historyAndProcessing() {
        val batch = """{"batchId":"$serverId","clientId":12,"fileCount":2,"status":"complete",
            "summary":{"done":1,"extracting":1}}"""
        server.enqueue(MockResponse().setBody("""{"batches":[$batch]}"""))
        val row = api.history(client.id).single()
        assertEquals("/v1/clients/12/batches?limit=20", server.takeRequest().path)
        assertEquals(R.string.api_processing, row.stateLabel())
        server.enqueue(MockResponse().setBody("""{"batchId":"$serverId","finished":true,
            "items":[{"fileName":"scan.pdf","outcome":"created","state":"split",
            "parts":[{"documentId":1,"state":"done"},{"documentId":2,"state":"review"}]}]}"""))
        val detail = api.status(client.id, row.id)
        assertEquals("/v1/batches/$serverId", server.takeRequest().path)
        assertEquals("review", detail.items.single().parts.last().state)
        assertEquals(R.string.api_review, detail.stateLabel())
        assertTrue(detail.finished)
        assertEquals(R.string.api_done, detail.copy(items = emptyList()).stateLabel())
        server.enqueue(MockResponse().setBody("""[$batch]"""))
        assertEquals(row, api.history(client.id).single())
    }

    @Test fun rateLimitAndClientErrors() {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "90"))
        val now = System.currentTimeMillis()
        val limit = assertThrows(ApiFailure::class.java) { api.history(client.id) }
        assertTrue(limit.retryAt >= now + 90_000)
        assertTrue(limit.temporary)
        server.enqueue(MockResponse().setResponseCode(404)
            .setBody("""{"error":"client_not_found","message":"Klient nenalezen"}"""))
        val missing = assertThrows(ApiFailure::class.java) { api.history(client.id) }
        assertEquals("client_not_found", missing.code)
        assertFalse(missing.temporary)
    }

    @Test fun pdfPages() {
        val bytes = byteArrayOf(-1, -40, 0, -1, -39)
        val pdf = ByteArrayOutputStream()
        writePages(List(3) { JpegPage(36, 48) { bytes.inputStream() } }, pdf)
        val text = pdf.toString("ISO-8859-1")
        assertTrue(text.contains("/Count 3 /Kids [3 0 R 7 0 R 11 0 R]"))
        assertEquals(3, Regex("/Filter /DCTDecode").findAll(text).count())
        val xref = text.substringAfter("startxref\n").substringBefore('\n').toInt()
        assertTrue(text.startsWith("xref\n", xref))
        text.substring(xref).lines().drop(3).take(14).forEachIndexed { index, row ->
            assertTrue(text.startsWith("${index+1} 0 obj", row.take(10).toInt()))
        }
    }
}
