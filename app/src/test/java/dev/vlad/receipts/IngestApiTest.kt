package dev.vlad.receipts

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class IngestApiTest {
    private val server = MockWebServer()
    private val auth = Credentials("ctl_dev_example", "example-id", "example-secret")
    private val api = IngestApi(auth, server.url("/api/ingest/v1/"))

    @After fun close() = server.shutdown()

    @Test fun clients() {
        server.enqueue(MockResponse().setBody("""{"clients":[{"id":12,"name":"Fiction","ic":"01234",
            "abbreviation":"XYZ","dic":"CZ01234","mailboxes":[{"id":2,"label":"Demo","provider":"imap",
            "address":"demo@example.test","enabled":true}],"emails":["demo@example.test"]}]}"""))
        val client = api.clients().single()
        assertTrue(listOf("fic", "012", "xyZ").all(client::matches))
        assertFalse(client.matches("other"))
        assertEquals("CZ01234", client.dic)
        assertEquals(ServerClient(12, "Fiction", "01234", "XYZ"), client.identity())
        val request = server.takeRequest()
        assertEquals("/api/ingest/v1/clients", request.path)
        assertEquals("Bearer ${auth.device}", request.getHeader("Authorization"))
        assertEquals(auth.clientId, request.getHeader("CF-Access-Client-Id"))
        assertEquals(auth.secret, request.getHeader("CF-Access-Client-Secret"))
        assertFalse(Credentials("ctl_dev_", "id", "secret").valid())
        assertFalse(Credentials(auth.device, "id\ninvalid", "secret").valid())
    }

    @Test fun rejectAmbiguousClientIds() {
        for (invalid in listOf("0", "-1", "12.5", "9223372036854775809", "12")) {
            server.enqueue(MockResponse().setBody("""{"clients":[{"id":12,"name":"First"},
                {"id":$invalid,"name":"Second"}]}"""))
            assertThrows(IllegalArgumentException::class.java) { api.clients() }
        }
        server.enqueue(MockResponse().setBody("""{"clients":[]}"""))
        assertTrue(api.clients().isEmpty())
    }

    @Test fun accessAndErrors() {
        fun failure(response: MockResponse): ApiFailure {
            server.enqueue(response)
            return assertThrows(ApiFailure::class.java) { api.clients() }
        }
        assertEquals(R.string.api_cloudflare, failure(MockResponse().setResponseCode(302)
            .addHeader("Location", "https://login.cloudflareaccess.com/")).label)
        assertEquals(1, server.requestCount)
        assertEquals(R.string.api_cloudflare, failure(MockResponse().setBody(" <html>")).label)
        listOf(auth.device, auth.secret, auth.clientId).forEach {
            val error = failure(MockResponse().setResponseCode(401).setBody("""{"message":"echo $it"}"""))
            assertEquals("", error.detail)
            assertEquals(R.string.api_token, error.label)
        }
        assertEquals("Chyba", failure(MockResponse().setResponseCode(415)
            .setBody("""{"message":"Chyba"}""")).detail)
    }

    @Test fun limits() {
        val window = RequestWindow()
        repeat(120) { assertEquals(0L, window.reserve(10L, true)) }
        assertEquals(60_010L, window.reserve(20L, false))
        assertEquals(3_600_010L, window.reserve(60_010L, true))
        assertEquals(0L, window.reserve(60_010L, false))
        assertEquals(0L, window.reserve(3_600_010L, true))
        assertEquals(31_000L, retryAfter("30", 1000))
        assertEquals(60_000L, retryAfter("Thu, 01 Jan 1970 00:01:00 GMT", 1000))
    }
}
