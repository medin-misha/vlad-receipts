package dev.vlad.receipts

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal const val INGEST_URL = "https://cfo.here/api/ingest/v1"

internal class Credentials(val device: String, val clientId: String, val secret: String) {
    fun valid() = device.startsWith("ctl_dev_") && device.length > 8 &&
        listOf(device, clientId, secret).all { it.isNotEmpty() && it.all { c -> c.code in 33..126 } }

    fun safe(value: String): String {
        if (listOf(device, clientId, secret).any { value.contains(it, ignoreCase = true) }) return ""
        return value.replace(Regex("ctl_dev_\\S+"), "…")
    }
}

internal data class ServerMailbox(
    val id: Long, val label: String, val provider: String, val address: String, val enabled: Boolean
)

internal data class ServerClient(
    val id: Long, val name: String, val ic: String, val abbreviation: String,
    val dic: String = "", val mailboxes: List<ServerMailbox> = emptyList(), val emails: List<String> = emptyList()
) {
    // The outbox needs an identity, not a second copy of the contact directory.
    fun identity() = ServerClient(id, name, ic, abbreviation)

    fun matches(query: String) = listOf(name, ic, abbreviation).any { it.contains(query.trim(), true) }
}

internal class ApiFailure(
    val label: Int, val detail: String = "", val status: Int = 0, val code: String = "",
    val retryAt: Long = 0
) : Exception() {
    val temporary get() = status == 429 || status in 500..599
}

internal fun JsonObject.string(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

internal fun retryAfter(header: String?, now: Long): Long {
    val seconds = header?.trim()?.toLongOrNull()
    if (seconds != null && seconds in 0..(Long.MAX_VALUE - now) / 1000) return now + seconds * 1000
    return runCatching {
        ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()?.coerceAtLeast(now) ?: (now + 60_000)
}

internal class RequestWindow(
    val requests: MutableList<Long> = mutableListOf(),
    val uploads: MutableList<Long> = mutableListOf(),
    var blockedUntil: Long = 0
) {
    fun reserve(now: Long, upload: Boolean): Long {
        requests.removeAll { it <= now - 60_000 }
        uploads.removeAll { it <= now - 3_600_000 }
        val until = maxOf(blockedUntil, if (requests.size >= 120) requests.first() + 60_000 else 0,
            if (upload && uploads.size >= 120) uploads.first() + 3_600_000 else 0)
        if (until > now) return until
        requests.add(now)
        if (upload) uploads.add(now)
        return 0
    }
}

internal class IngestApi(
    private val credentials: Credentials,
    private val base: HttpUrl = "$INGEST_URL/".toHttpUrl(),
    private val reserve: (Boolean) -> Unit = {},
    private val pause: (Long) -> Unit = {}
) {
    companion object {
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS).build()
    }

    fun clients(): List<ServerClient> {
        val root = request("clients").asJsonObject
        val clients = root.getAsJsonArray("clients").map {
            val obj = it.asJsonObject
            val boxes = obj["mailboxes"]?.takeIf { it.isJsonArray }?.asJsonArray?.map { entry ->
                val box = entry.asJsonObject
                ServerMailbox(box["id"].asLong, safe(box.string("label")), safe(box.string("provider")),
                    safe(box.string("address")), box.string("enabled") == "true")
            }.orEmpty()
            val emails = obj["emails"]?.takeIf { it.isJsonArray }?.asJsonArray?.map { address ->
                safe(address.asString)
            }.orEmpty()
            ServerClient(obj["id"].asLong, safe(obj.string("name")), safe(obj.string("ic")),
                safe(obj.string("abbreviation")), safe(obj.string("dic")), boxes, emails)
                .also { row -> require(row.id > 0 && row.name.isNotBlank()) }
        }
        require(clients.distinctBy { it.id }.size == clients.size)
        return clients
    }

    internal fun request(path: String, body: RequestBody? = null, key: String? = null): JsonElement {
        val url = requireNotNull(base.resolve(path))
        require(url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
            url.encodedPath.startsWith(base.encodedPath))
        require(credentials.valid())
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${credentials.device}")
            .header("CF-Access-Client-Id", credentials.clientId)
            .header("CF-Access-Client-Secret", credentials.secret)
            .header("Accept", "application/json")
        if (body != null) request.post(body).header("Idempotency-Key", checkNotNull(key))
        reserve(body != null)
        http.newCall(request.build()).execute().use { response ->
            val status = response.code
            val location = response.header("Location")?.let(url::resolve)?.host
            val retryAt = if (status == 429) retryAfter(response.header("Retry-After"), System.currentTimeMillis())
                .also(pause) else 0
            val raw = response.body?.string().orEmpty().trimStart()
            if ((status in 300..399 && location?.endsWith(".cloudflareaccess.com") == true) ||
                response.header("Content-Type").orEmpty().contains("text/html", true) || raw.startsWith("<")) {
                throw ApiFailure(R.string.api_cloudflare, status = status, retryAt = retryAt)
            }
            val json = runCatching { JsonParser.parseString(raw) }.getOrNull()
            if (status != 200 && !(body != null && status == 201)) {
                val error = json?.takeIf { it.isJsonObject }?.asJsonObject
                val label = when (status) {
                    401 -> R.string.api_token
                    404 -> R.string.api_missing
                    413 -> R.string.api_size
                    415 -> R.string.api_format
                    429 -> R.string.api_limit
                    else -> R.string.api_error
                }
                throw ApiFailure(label, credentials.safe(error?.string("message").orEmpty()), status,
                    credentials.safe(error?.string("error").orEmpty()), retryAt)
            }
            if (json == null || !(json.isJsonObject || json.isJsonArray)) throw ApiFailure(R.string.api_response)
            return json
        }
    }

    fun safe(text: String) = credentials.safe(text)
}

internal fun Exception.asFailure() = when (this) {
    is ApiFailure -> this
    is IOException -> ApiFailure(R.string.api_offline, status = 503)
    else -> ApiFailure(R.string.api_response)
}
