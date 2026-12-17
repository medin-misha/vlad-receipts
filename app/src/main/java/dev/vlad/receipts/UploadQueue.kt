package dev.vlad.receipts

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val uploadTime = DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm").withZone(ZoneId.systemDefault())

@Composable
internal fun ColumnScope.UploadQueue(server: ServerModel) {
    Header(stringResource(R.string.api_history), server::back)
    val selected = server.selected
    val batches = server.queue.filter { selected == null || it.client.id == selected.id }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        server.sendError?.let { item { FailureMessage(it) } }
        if (batches.isEmpty()) item { Text(stringResource(R.string.api_no_batches), color = Muted) }
        items(batches, key = { it.id }) { batch ->
            Surface(color = Color.White, shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(batch.client.name, fontWeight = FontWeight.Bold)
                    Text(uploadTime.format(Instant.ofEpochMilli(batch.time)), color = Muted)
                    Text(stringResource(batch.kind.label) + " · " + stringResource(R.string.api_documents, batch.files.size))
                    Text(stringResource(when {
                        batch.stopped -> R.string.api_failed
                        batch.result != null -> R.string.api_sent
                        else -> R.string.api_queued
                    }), fontWeight = FontWeight.Bold, color = Pine)
                    if (batch.error.isNotBlank()) Text(batch.error, color = MaterialTheme.colorScheme.error)
                    if (batch.stopped && selected != null) {
                        TextButton({ server.retry(batch) }, enabled = !server.preparing) {
                            Text(stringResource(R.string.api_retry_client, selected.name))
                        }
                    }
                    batch.result?.items?.forEach { row ->
                        val outcome = when (row.outcome) {
                            "created" -> R.string.api_created
                            "duplicate" -> R.string.api_duplicate
                            "rejected" -> R.string.api_rejected
                            else -> R.string.api_sent
                        }
                        Text(listOf(row.name, stringResource(outcome), row.reason)
                            .filter(String::isNotBlank).joinToString(" · "))
                    }
                }
            }
        }
    }
}
