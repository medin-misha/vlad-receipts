package dev.vlad.receipts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val uploadTime = DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm").withZone(ZoneId.systemDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.UploadQueue(server: ServerModel) {
    val client = server.selected
    val batches = server.queue.filter { client == null || it.client.id == client.id }
    val known = batches.mapNotNull { it.result?.id }.toSet()
    var remote by remember(client) { mutableStateOf<List<BatchReport>>(emptyList()) }
    var selected by remember(client) { mutableStateOf<BatchReport?>(null) }
    var error by remember(client) { mutableStateOf<ApiFailure?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    val current = selected
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val local = current?.let { row -> batches.find { it.result?.id == row.id } }
    val clientId = client?.id ?: local?.client?.id
    val close = { if (current != null) selected = null else server.back() }
    BackHandler { close() }
    Header(stringResource(if (current == null) R.string.api_history else R.string.api_results), close)
    LaunchedEffect(lifecycle, clientId, current?.id, request, known) {
        error = null
        refreshing = false
        if (clientId == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                refreshing = true
                try {
                    if (current == null) remote = server.history(clientId)
                    else selected = server.status(clientId, current.id, local)
                    error = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val failure = e.asFailure()
                    error = failure
                    if (failure.code == "client_not_found") server.refresh()
                    if (!failure.temporary) break
                } finally {
                    refreshing = false
                }
                if (current != null && selected?.finished == true) break
                if (current == null && remote.none { !it.finished } && error == null) break
                delay(maxOf(20_000L, (error?.retryAt ?: 0) - System.currentTimeMillis()))
            } while (true)
        }
    }
    PullToRefreshBox(refreshing, { request++ }, Modifier.weight(1f)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            server.sendError?.let { item { FailureMessage(it) } }
            error?.let { item { FailureMessage(it) } }
            if (current != null) {
                item {
                    Text(local?.client?.name ?: client?.name.orEmpty(), fontWeight = FontWeight.Bold)
                    Text(current.id, color = Muted)
                    val state = current.stateLabel()
                    val title = if (state == R.string.api_duplicate) R.string.api_no_new_documents else state
                    Text(stringResource(title), color = Pine, fontWeight = FontWeight.Bold)
                    OutcomeCounts(current.outcomes)
                    current.summary.filterValues { it > 0 }.forEach { (state, count) ->
                        Text(stateText(state) + " · " + count)
                    }
                }
                itemsIndexed(current.items) { index, row ->
                    Surface(color = Color.White, shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ItemResult(row, stringResource(R.string.api_file_number, index + 1))
                            row.parts.forEachIndexed { part, child ->
                                HorizontalDivider(color = Leaf)
                                ItemResult(child, stringResource(R.string.api_part_number, part + 1))
                            }
                        }
                    }
                }
            } else {
                if (batches.isEmpty() && remote.isEmpty() && !refreshing) {
                    item { Text(stringResource(R.string.api_no_batches), color = Muted) }
                }
                items(batches, key = { it.id }) { batch ->
                    val report = batch.result
                    val latest = remote.find { it.id == report?.id }
                    BatchCard(batch.client.name, uploadTime.format(Instant.ofEpochMilli(batch.time)),
                        batch, report?.forHistory(latest), server) {
                        selected = report
                    }
                }
                items(remote.filterNot { it.id in known }, key = { "remote-${it.id}" }) { row ->
                    val date = runCatching { uploadTime.format(Instant.parse(row.date)) }.getOrDefault(row.date)
                    BatchCard(client?.name.orEmpty(), date, null, row, server) { selected = row }
                }
            }
        }
    }
}

@Composable
private fun BatchCard(name: String, date: String, batch: PendingBatch?, report: BatchReport?,
                      server: ServerModel, open: () -> Unit) {
    Surface(onClick = open, enabled = report != null, color = Color.White, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, fontWeight = FontWeight.Bold)
            Text(date.ifBlank { report?.id.orEmpty() }, color = Muted)
            val kind = batch?.let { stringResource(it.kind.label) + " · " }.orEmpty()
            Text(kind + stringResource(R.string.api_documents, batch?.files?.size ?: report?.count ?: 0))
            val state = when {
                batch?.stopped == true -> R.string.api_failed
                report != null -> report.stateLabel()
                else -> R.string.api_queued
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(state), Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Pine)
                if (report != null) Glyph(Symbol.Forward, color = Pine)
            }
            report?.outcomes?.let { counts ->
                if (counts.duplicates > 0 && state != R.string.api_duplicate) OutcomeCounts(counts)
            }
            if (batch != null && batch.error.isNotBlank()) Text(batch.error, color = MaterialTheme.colorScheme.error)
            val selected = server.selected
            if (selected != null && batch != null && server.canRetry(batch, selected)) {
                TextButton({ server.retry(batch) }, enabled = !server.preparing) {
                    Text(stringResource(R.string.api_retry_client, selected.name))
                }
            }
        }
    }
}

@Composable
private fun OutcomeCounts(counts: BatchOutcomes) {
    if (counts.created > 0) Text(stringResource(R.string.api_created) + " · " + counts.created)
    if (counts.duplicates > 0) Text(stringResource(R.string.api_duplicate) + " · " + counts.duplicates)
    if (counts.rejected > 0) Text(stringResource(R.string.api_rejected) + " · " + counts.rejected)
}

@Composable
private fun ItemResult(row: ReportItem, fallback: String) {
    Text(row.name.ifBlank { fallback }, fontWeight = FontWeight.SemiBold)
    val outcome = when (row.outcome) {
        "created" -> stringResource(R.string.api_created)
        "duplicate" -> stringResource(R.string.api_duplicate)
        "rejected" -> stringResource(R.string.api_rejected)
        else -> row.outcome
    }
    Text(listOf(outcome, stateText(row.state), row.reason).filter(String::isNotBlank).joinToString(" · "),
        color = if (row.outcome == "rejected" || row.state == "error") MaterialTheme.colorScheme.error else Pine)
}

@Composable
private fun stateText(state: String) = when (state) {
    "pending" -> stringResource(R.string.api_queued)
    "extracting" -> stringResource(R.string.api_processing)
    "review" -> stringResource(R.string.api_review)
    "done" -> stringResource(R.string.api_done)
    "error" -> stringResource(R.string.api_failed)
    "split" -> stringResource(R.string.api_split)
    "deleted" -> stringResource(R.string.api_deleted)
    else -> state
}
