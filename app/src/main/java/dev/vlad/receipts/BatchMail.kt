package dev.vlad.receipts

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun gmailIntent(
    context: Context, series: ReceiptSeries, fields: MailFields, file: File, number: Int, total: Int
): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.mail", file)
    val part = context.getString(R.string.mail_part, number, total)
    val body = buildString {
        fun line(label: Int, value: String) {
            if (value.isNotEmpty()) appendLine(context.getString(R.string.mail_line, context.getString(label), value))
        }
        appendLine(series.title)
        appendLine(part)
        appendLine()
        line(R.string.client, fields.client.name)
        line(R.string.receipt_type, fields.receiptType)
        appendLine()
        line(R.string.mail_batch_id, series.id)
    }
    return Intent(Intent.ACTION_SEND).apply {
        setPackage("com.google.android.gm")
        type = "application/zip"
        putExtra(Intent.EXTRA_EMAIL, arrayOf(fields.client.email))
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.mail_subject, series.title, part))
        putExtra(Intent.EXTRA_TEXT, body)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

@Composable
internal fun BatchMailScreen(series: ReceiptSeries, close: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val cache = File(context.cacheDir, "mail")
    val store = rememberClientStore()
    val directory = store.directory
    var selectedId by rememberSaveable { mutableStateOf(directory.suggested?.id) }
    var type by rememberSaveable { mutableStateOf("") }
    val client = directory.clients.find { it.id == selectedId }
    val fields = if (client != null && type.isNotBlank()) MailFields(client, type) else null
    var preparing by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var archives by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var opened by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    val batch = remember(series) {
        val resolver = context.applicationContext.contentResolver
        MailBatch(series.id, series.title, series.created, series.items.map { item ->
            val receipt = item.receipt
            MailReceipt(item.id, item.label, receipt.timestamp, receipt.bytes, receipt.isPhoto) {
                resolver.openInputStream(receipt.uri) ?: throw IOException()
            }
        })
    }
    val count = remember(batch) {
        try { mailParts(batch.items).size } catch (_: IOException) { 0 }
    }

    fun open(index: Int) {
        val details = fields ?: return
        val file = File(cache, archives[index])
        error = when {
            !file.isFile -> R.string.mail_missing
            else -> try {
                context.startActivity(gmailIntent(context, series, details, file, index + 1, archives.size))
                if (directory.lastId != details.client.id) store.update(directory.copy(lastId = details.client.id))
                if (index !in opened) opened = opened + index
                0
            } catch (_: ActivityNotFoundException) {
                R.string.gmail_missing
            } catch (_: SecurityException) {
                R.string.gmail_missing
            }
        }
    }

    fun prepare() {
        if (preparing || fields == null) return
        focus.clearFocus()
        preparing = true
        error = 0
        scope.launch {
            try {
                val files = withContext(Dispatchers.IO) { batch.export(cache, fields) }
                archives = files.map { it.name }
                opened = emptyList()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) open(0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AttachmentTooLarge) {
                error = R.string.mail_too_large
            } catch (_: Exception) {
                error = R.string.mail_failed
            } finally {
                preparing = false
            }
        }
    }

    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().imePadding()) {
        Header(stringResource(R.string.send_gmail), close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(20.dp), color = Pine, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(series.title, color = Paper, style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.batch_summary, receiptCount(series.items.size),
                        Formatter.formatShortFileSize(context, batch.items.sumOf { it.bytes })), color = Mint)
                }
            }
            if (count > 1) Text(stringResource(R.string.mail_parts, count), color = Pine)
            if (archives.isEmpty()) {
                Text(stringResource(R.string.client), color = Muted, fontWeight = FontWeight.SemiBold)
                ClientPicker(store, client, !preparing) { selectedId = it.id }
                OutlinedTextField(type, { if (it.length <= 100) type = it },
                    Modifier.fillMaxWidth(), enabled = !preparing, singleLine = true,
                    label = { Text(stringResource(R.string.receipt_type)) })
                Text(stringResource(R.string.mail_hint), color = Muted)
            } else {
                Text(client?.email.orEmpty(), fontWeight = FontWeight.SemiBold)
                Text(type.trim(), color = Muted)
                archives.indices.forEach { index ->
                    OutlinedButton({ open(index) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Glyph(Symbol.Mail)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(stringResource(R.string.mail_part, index + 1, archives.size))
                            if (index in opened) Text(stringResource(R.string.mail_opened),
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            if (error != 0) Text(stringResource(error), Modifier.padding(bottom = 8.dp),
                color = MaterialTheme.colorScheme.error)
            if (archives.isEmpty()) {
                Button(::prepare, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    enabled = fields != null && !preparing, shape = RoundedCornerShape(20.dp)) {
                    if (preparing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Glyph(Symbol.Mail)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(if (preparing) R.string.mail_prepare else R.string.mail_open))
                }
            } else {
                Secondary(stringResource(R.string.mail_edit), { archives = emptyList(); error = 0 }, Symbol.Edit)
            }
        }
    }
}

@Composable
private fun ClientPicker(store: ClientStore, selected: Client?, enabled: Boolean, select: (Client) -> Unit) {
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
        ClientRow(selected, { choosing = true }, enabled) { Glyph(Symbol.Forward, color = Pine) }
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
