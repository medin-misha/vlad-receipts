package dev.vlad.receipts

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ServerScreen(model: ReceiptsModel) {
    val server = model.server
    BackHandler { server.back() }
    Column(Modifier.fillMaxSize().imePadding()) {
        when (server.page) {
            ServerPage.Settings -> ServerSettings(server)
            ServerPage.Send -> SendToServer(server)
            ServerPage.Queue -> UploadQueue(server)
            ServerPage.Clients -> ServerClients(server) {
                server.page = null
                model.camera()
            }
            null -> Unit
        }
    }
}

@Composable
private fun ServerSettings(server: ServerModel) {
    Header(stringResource(R.string.server), server::back)
    // Keep secrets out of activity saved state. Never prefill decrypted credentials.
    var token by remember { mutableStateOf("") }
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.api_address), color = Muted)
        Text(INGEST_URL, fontWeight = FontWeight.SemiBold)
        Text(stringResource(if (server.configured) R.string.api_replace else R.string.api_setup))
        CredentialField(R.string.api_device, token) { token = it }
        CredentialField(R.string.api_id, id) { id = it }
        CredentialField(R.string.api_secret, secret) { secret = it }
        val credentials = Credentials(token, id, secret)
        if (token.isNotEmpty() && !token.startsWith("ctl_dev_")) Text(stringResource(R.string.api_prefix))
        server.failure?.let { FailureMessage(it) }
        Button({ server.save(credentials) }, enabled = !server.saving && credentials.valid(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text(stringResource(R.string.save)) }
    }
}

@Composable
private fun CredentialField(label: Int, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, { onChange(it.trim()) }, Modifier.fillMaxWidth(),
        singleLine = true, label = { Text(stringResource(label)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
}

@Composable
internal fun FailureMessage(error: ApiFailure) {
    Text(listOf(stringResource(error.label), error.detail).filter(String::isNotBlank).joinToString("\n"),
        color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun ClientPicker(client: ServerClient?, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(18.dp), color = Leaf) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Glyph(Symbol.Client, color = Pine)
            Column(Modifier.weight(1f)) {
                Text(client?.name ?: stringResource(R.string.select_client), fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (client != null && client.subtitle.isNotBlank()) Text(client.subtitle, color = Muted)
            }
            Glyph(Symbol.Forward, color = Pine)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.ServerClients(server: ServerModel, scan: () -> Unit) {
    Header(stringResource(if (server.pickingClient) R.string.select_client else R.string.server_clients), server::back) {
        TextButton({ server.page = ServerPage.Settings }, enabled = !server.preparing) { Text(stringResource(R.string.settings)) }
    }
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { if (it.isNotEmpty()) server.importFiles(it) }
    var query by remember { mutableStateOf("") }
    Column(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (server.preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.api_search)) })
        PullToRefreshBox(server.refreshing, server::refresh, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                server.sendError?.let { item { FailureMessage(it) } }
                server.failure?.let { item { FailureMessage(it) } }
                val rows = server.clients.filter { it.matches(query) }
                if (rows.isEmpty() && !server.refreshing && server.failure == null) item {
                    Text(stringResource(if (server.clients.isEmpty()) R.string.api_no_clients else R.string.api_empty),
                        color = Muted)
                }
                items(rows, key = { it.id }) { client ->
                    val active = server.selected?.id == client.id
                    Surface(onClick = { server.selectClient(client.id) }, enabled = !server.preparing, shape = RoundedCornerShape(18.dp),
                        color = if (active) Leaf else Color.White) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(client.name, fontWeight = FontWeight.SemiBold)
                                if (client.subtitle.isNotBlank()) Text(client.subtitle, color = Muted)
                            }
                            if (active) Glyph(Symbol.Check, color = Pine)
                        }
                    }
                }
            }
        }
        if (server.pickingClient) return@Column
        if (!server.preparing) server.selected?.let {
            Text(it.name, color = Pine, fontWeight = FontWeight.Bold)
            if (server.sources.isEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({
                        try {
                            picker.launch(supportedTypes.values.distinct().toTypedArray())
                        } catch (_: ActivityNotFoundException) {
                            server.sendError = ApiFailure(R.string.gallery_error)
                        }
                    }, enabled = !server.preparing) {
                        Text(stringResource(R.string.api_files))
                    }
                    TextButton({ server.page = ServerPage.Queue }) { Text(stringResource(R.string.api_history)) }
                }
                Primary(stringResource(R.string.new_batch), Symbol.Scan, scan)
            } else {
                Primary(stringResource(R.string.api_continue), Symbol.Forward) { server.page = ServerPage.Send }
            }
        }
        if (server.selected == null && server.queue.isNotEmpty()) {
            TextButton({ server.page = ServerPage.Queue }) { Text(stringResource(R.string.api_history)) }
        }
        Spacer(Modifier.height(6.dp))
    }
}

internal val ServerClient.subtitle get() = listOf(abbreviation, ic).filter(String::isNotBlank).joinToString(" · ")
