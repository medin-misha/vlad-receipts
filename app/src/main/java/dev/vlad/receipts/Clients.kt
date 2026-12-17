package dev.vlad.receipts

import android.content.Context
import android.content.SharedPreferences
import android.util.Patterns
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit

internal class ClientStore(private val preferences: SharedPreferences) {
    var directory by mutableStateOf(ClientDirectory.decode(preferences.getString("directory", null)))
        private set

    fun update(next: ClientDirectory) {
        preferences.edit { putString("directory", next.encode()) }
        directory = next
    }
}

@Composable
internal fun rememberClientStore(): ClientStore {
    val context = LocalContext.current
    return remember { ClientStore(context.getSharedPreferences("clients", Context.MODE_PRIVATE)) }
}

@Composable
internal fun ColumnScope.ClientsTab(store: ClientStore) {
    val directory = store.directory
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    if (directory.clients.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(92.dp).background(Leaf, RoundedCornerShape(28.dp)), Alignment.Center) {
                Glyph(Symbol.Client, Modifier.size(48.dp), Pine)
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.empty_clients), fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.empty_clients_hint), Modifier.padding(12.dp).widthIn(max = 300.dp),
                color = Muted, textAlign = TextAlign.Center)
        }
    } else {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(directory.clients, key = { it.id }) { client ->
                ClientRow(client, { editing = client.id }) {
                    RoundAction(Symbol.Delete, stringResource(R.string.delete_client, client.name),
                        { deleting = client.id }, background = Paper)
                }
            }
        }
    }
    Primary(stringResource(R.string.add_client), Symbol.Plus) { adding = true }

    if (adding || editing != null) {
        val existing = directory.clients.find { it.id == editing }
        ClientEditor(existing, { adding = false; editing = null }) { client ->
            store.update(directory.save(client))
            adding = false
            editing = null
        }
    }
    directory.clients.find { it.id == deleting }?.let { client ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_client, client.name)) },
            text = { Text(client.email) },
            confirmButton = {
                TextButton({
                    store.update(directory.delete(client.id))
                    deleting = null
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
internal fun ClientRow(
    client: Client, select: () -> Unit, enabled: Boolean = true, showEmail: Boolean = true,
    trailing: @Composable () -> Unit = {}
) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color.White) {
        Row(Modifier.clickable(enabled = enabled, onClick = select).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(Leaf, RoundedCornerShape(14.dp)), Alignment.Center) {
                Glyph(Symbol.Client, color = Pine)
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(client.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (showEmail) Text(client.email, color = Muted, fontSize = 14.sp)
            }
            trailing()
        }
    }
}

@Composable
internal fun ClientEditor(existing: Client?, close: () -> Unit, save: (Client) -> Unit) {
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var email by rememberSaveable { mutableStateOf(existing?.email.orEmpty()) }
    val valid = Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()
    val invalid = email.isNotBlank() && !valid
    val context = LocalContext.current
    val presets = remember {
        if (existing == null) presetContacts(context.getSharedPreferences("mail_presets", Context.MODE_PRIVATE).all)
        else emptyList()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (existing == null) R.string.add_client else R.string.edit_client)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (presets.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        TextButton({ expanded = true }) { Text(stringResource(R.string.from_preset)) }
                        DropdownMenu(expanded, { expanded = false }) {
                            presets.forEach { preset ->
                                DropdownMenuItem(text = { Column { Text(preset.name); Text(preset.email, color = Muted) } },
                                    onClick = {
                                        name = preset.name
                                        email = preset.email
                                        expanded = false
                                    })
                            }
                        }
                    }
                }
                OutlinedTextField(name, { if (it.length <= 100) name = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(stringResource(R.string.name)) })
                OutlinedTextField(email, { if (it.length <= 254) email = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.client_email)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), isError = invalid,
                    supportingText = if (invalid) {{ Text(stringResource(R.string.mail_invalid)) }} else null)
            }
        },
        confirmButton = {
            TextButton({
                save(existing?.copy(name = name.trim(), email = email.trim()) ?: Client(name.trim(), email.trim()))
            }, enabled = valid && name.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
internal fun ClientPicker(
    store: ClientStore, selected: Client?, enabled: Boolean = true, showEmail: Boolean = true,
    select: (Client) -> Unit
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val clients = store.directory.clients
    if (selected == null) {
        OutlinedButton({ if (clients.isEmpty()) adding = true else choosing = true },
            Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled) {
            Glyph(Symbol.Client)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(if (clients.isEmpty()) R.string.add_client else R.string.select_client))
        }
    } else {
        ClientRow(selected, { choosing = true }, enabled, showEmail) { Glyph(Symbol.Forward, color = Pine) }
    }
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.select_client)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(clients, key = { it.id }) { client ->
                    ClientRow(client, { select(client); choosing = false }) {
                        if (client.id == selected?.id) Glyph(Symbol.Check, color = Pine)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ choosing = false; adding = true }) { Text(stringResource(R.string.add_client)) }
        },
        dismissButton = { TextButton({ choosing = false }) { Text(stringResource(R.string.cancel)) } }
    )
    if (adding) ClientEditor(null, { adding = false }) { client ->
        store.update(store.directory.save(client))
        select(client)
        adding = false
    }
}
