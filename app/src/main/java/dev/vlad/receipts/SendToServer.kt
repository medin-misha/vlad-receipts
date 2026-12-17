package dev.vlad.receipts

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun ColumnScope.SendToServer(server: ServerModel) {
    Header(stringResource(R.string.api_send), server::back)
    Column(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Surface(onClick = { server.page = ServerPage.Clients }, enabled = !server.preparing,
                    color = Leaf, shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(server.selected?.name ?: stringResource(R.string.select_client),
                                fontWeight = FontWeight.Bold)
                            Text(server.selected?.subtitle.orEmpty(), color = Muted)
                        }
                        Glyph(Symbol.Forward, color = Pine)
                    }
                }
            }
            item {
                Text(stringResource(R.string.api_kind), fontWeight = FontWeight.SemiBold)
                DocumentKind.entries.forEach { type ->
                    Row(Modifier.fillMaxWidth().toggleable(server.kind == type, enabled = !server.preparing) {
                        server.kind = type
                    }.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(server.kind == type, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(type.label))
                    }
                }
                OutlinedTextField(server.note, {
                    if (it.codePointCount(0, it.length) <= 500) server.note = it
                }, Modifier.fillMaxWidth(), enabled = !server.preparing, maxLines = 5,
                    label = { Text(stringResource(R.string.api_note)) },
                    supportingText = { Text(stringResource(R.string.api_chars,
                        server.note.codePointCount(0, server.note.length))) })
            }
            item {
                Text(stringResource(R.string.api_documents, server.sources.count { !it.joinPrevious }),
                    fontWeight = FontWeight.Bold)
                if (server.scans && server.sources.size > 1) Text(stringResource(R.string.api_join_hint), color = Muted)
            }
            itemsIndexed(server.sources) { index, file ->
                Surface(color = Color.White, shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(file.name)
                        if (server.scans && index > 0 && file.type == "image/jpeg" &&
                            server.sources[index-1].type == "image/jpeg") {
                            Row(Modifier.fillMaxWidth().toggleable(file.joinPrevious, enabled = !server.preparing) {
                                server.sources = server.sources.toMutableList().apply {
                                    set(index, file.copy(joinPrevious = it))
                                }
                            }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(file.joinPrevious, onCheckedChange = null)
                                Spacer(Modifier.width(10.dp))
                                Text(stringResource(R.string.api_join))
                            }
                        }
                    }
                }
            }
        }
        server.sendError?.let { FailureMessage(it) }
        Button(server::send, enabled = !server.preparing && server.selected != null && server.sources.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(if (server.preparing) R.string.api_preparing else R.string.api_submit))
        }
        Spacer(Modifier.height(8.dp))
    }
}
