package dev.vlad.receipts

import com.google.gson.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.UUID

internal const val FILE_LIMIT = 50_000_000L
internal const val REQUEST_LIMIT = 200_000_000L
internal const val COUNT_LIMIT = 200

internal enum class DocumentKind(val value: String, val label: Int) {
    Receipt("receipt", R.string.receipt),
    Invoice("received", R.string.api_invoice),
    Auto("auto", R.string.api_auto)
}

internal data class UploadFile(val path: String, val name: String, val type: String, val size: Long)

internal data class PendingBatch(
    val account: String, val client: ServerClient, val files: List<UploadFile>,
    val kind: DocumentKind, val note: String, val group: String,
    val id: String = UUID.randomUUID().toString(),
    val time: Long = System.currentTimeMillis(),
    val retryAt: Long = 0, val error: String = "", val stopped: Boolean = false,
    val result: BatchReport? = null
) {
    // All parts use a stable boundary so replaying a request also preserves its bytes.
    fun body(dir: File): MultipartBody {
        val form = MultipartBody.Builder(id).setType(MultipartBody.FORM)
            .addFormDataPart("kind", kind.value).addFormDataPart("clientBatchId", id)
        if (note.isNotBlank()) form.addFormDataPart("note", note)
        files.forEach {
            val file = File(dir, it.path)
            if (!file.isFile || file.length() != it.size) throw ApiFailure(R.string.api_file_missing)
            form.addFormDataPart("files", it.name, file.asRequestBody(it.type.toMediaType()))
        }
        return form.build()
    }

    fun canRetryFor(target: ServerClient) = stopped && result == null && client.id == target.id &&
        (client.ic.isBlank() || client.ic == target.ic)

    fun split(): List<PendingBatch> {
        require(files.size > 1)
        return files.chunked((files.size + 1) / 2).map {
            PendingBatch(account, client, it, kind, note, group)
        }
    }

    fun partition(dir: File): List<PendingBatch> {
        require(files.isNotEmpty() && note.codePointCount(0, note.length) <= 500)
        val result = mutableListOf<PendingBatch>()
        // Count multipart headers, UTF-8 filenames, note and delimiters as well as payloads.
        val empty = copy(files = emptyList()).body(dir).contentLength()
        var bytes = empty
        var part = mutableListOf<UploadFile>()
        for (file in files) {
            if (file.size !in 1..FILE_LIMIT) throw ApiFailure(R.string.api_size)
            val added = copy(files = listOf(file)).body(dir).contentLength() - empty
            if (part.size == COUNT_LIMIT || bytes + added > REQUEST_LIMIT) {
                result.add(copy(id = UUID.randomUUID().toString(), files = part))
                part = mutableListOf()
                bytes = empty
            }
            part.add(file)
            bytes += added
        }
        result.add(copy(files = part))
        return result
    }
}

internal data class ReportItem(
    val name: String, val outcome: String, val reason: String, val state: String,
    val parts: List<ReportItem>
)

internal data class BatchOutcomes(val created: Int, val duplicates: Int, val rejected: Int) {
    val empty get() = created == 0 && duplicates == 0 && rejected == 0
}

internal data class BatchReport(
    val id: String, val clientBatchId: String, val status: String, val finished: Boolean,
    val count: Int, val items: List<ReportItem>, val summary: Map<String, Int>, val date: String,
    private val totals: BatchOutcomes? = null
) {
    // Older outbox records and some detail responses only have per-file outcomes.
    val outcomes get() = BatchOutcomes(
        maxOf(totals?.created ?: 0, items.count { it.outcome == "created" }),
        maxOf(totals?.duplicates ?: 0, items.count { it.outcome == "duplicate" }),
        maxOf(totals?.rejected ?: 0, items.count { it.outcome == "rejected" })
    )
}

private fun IngestApi.item(obj: JsonObject): ReportItem {
    val name = listOf(obj.string("archive"), obj.string("fileName").ifBlank { obj.string("documentId") })
        .filter(String::isNotBlank).joinToString(" / ")
    val parts = obj["parts"]?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()
    return ReportItem(safe(name), safe(obj.string("outcome")), safe(obj.string("reason").ifBlank { obj.string("code") }),
        safe(obj.string("state")), parts.map { item(it.asJsonObject) })
}

internal fun IngestApi.report(obj: JsonObject, client: Long): BatchReport {
    val id = obj.string("batchId").ifBlank { obj.string("id") }
    require(UUID.fromString(id).toString().equals(id, true))
    require(obj.string("clientId").let { it.isEmpty() || it == client.toString() })
    val rows = obj["items"]?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()
    val summary = obj["summary"]?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet().orEmpty()
        .mapNotNull { (key, value) ->
            if (value.isJsonPrimitive) value.asString.toIntOrNull()?.let { safe(key) to it } else null
        }.toMap()
    fun total(key: String) = obj.string(key).toIntOrNull()?.coerceAtLeast(0) ?: 0
    return BatchReport(id, safe(obj.string("clientBatchId")), safe(obj.string("status")),
        obj.string("finished") == "true", obj.string("fileCount").toIntOrNull() ?: rows.count(),
        rows.map { item(it.asJsonObject) }, summary, safe(obj.string("createdAt")),
        BatchOutcomes(total("created"), total("duplicates"), total("rejected")))
}

internal fun IngestApi.upload(batch: PendingBatch, dir: File): BatchReport {
    val body = batch.body(dir)
    require(batch.files.size in 1..COUNT_LIMIT && body.contentLength() <= REQUEST_LIMIT)
    val json = request("clients/${batch.client.id}/batches", body, batch.id).asJsonObject
    if (json.string("batchId").isBlank() || json.string("clientBatchId").let { it.isNotBlank() && it != batch.id })
        throw ApiFailure(R.string.api_response)
    return report(json, batch.client.id)
}

internal fun IngestApi.history(client: Long): List<BatchReport> {
    val result = request("clients/$client/batches?limit=20")
    val batches = if (result.isJsonArray) result.asJsonArray else result.asJsonObject.getAsJsonArray("batches")
    return batches.take(20).map { report(it.asJsonObject, client) }
}

internal fun IngestApi.status(client: Long, id: String): BatchReport {
    val uuid = UUID.fromString(id)
    return report(request("batches/$uuid").asJsonObject, client).also { require(it.id.equals(id, true)) }
}

internal fun BatchReport.stateLabel(): Int {
    val results = outcomes
    val states = items.flatMap { listOf(it.state) + it.parts.map(ReportItem::state) } +
        summary.filterValues { it > 0 }.keys + status
    return when {
        "error" in states || "failed" in states || "rejected" in states || results.rejected > 0 -> R.string.api_failed
        results.created == 0 && results.duplicates >= maxOf(1, count, items.size) -> R.string.api_duplicate
        "review" in states -> R.string.api_review
        finished || "done" == status -> R.string.api_done
        "extracting" in states || "processing" in states -> R.string.api_processing
        "pending" in states || "queued" in states -> R.string.api_queued
        else -> R.string.api_sent
    }
}

// History can contain just "finished" and processing counters, without the intake result.
internal fun BatchReport.forHistory(latest: BatchReport?): BatchReport {
    if (latest == null) return this
    val processing = if (finished || latest.stateLabel() == R.string.api_sent) this else latest
    val intake = latest.outcomes.takeUnless { it.empty } ?: outcomes
    return processing.copy(totals = intake, count = maxOf(count, latest.count))
}
