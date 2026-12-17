package dev.vlad.receipts

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
    var selectedId by rememberSaveable { mutableStateOf(directory.selected?.id) }
    var type by rememberSaveable { mutableStateOf("") }
    val client = directory.clients.find { it.id == selectedId }
    var recipient by rememberSaveable(client?.id, client?.email) { mutableStateOf(client?.email.orEmpty()) }
    val validEmail = Patterns.EMAIL_ADDRESS.matcher(recipient.trim()).matches()
    val fields = if (client != null && validEmail && type.isNotBlank()) MailFields(client, type, recipient) else null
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
                ClientPicker(store, client, enabled = !preparing, showEmail = false) { selectedId = it.id }
                if (client != null) {
                    OutlinedTextField(recipient, { if (it.length <= 254) recipient = it },
                        Modifier.fillMaxWidth(), enabled = !preparing, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        label = { Text(stringResource(R.string.mail_recipient)) },
                        isError = !validEmail,
                        supportingText = if (!validEmail) {{ Text(stringResource(R.string.mail_invalid)) }} else null,
                        trailingIcon = if (!preparing && recipient != client.email) {{
                            RoundAction(Symbol.Rotate, stringResource(R.string.mail_reset_recipient),
                                { recipient = client.email }, background = Paper)
                        }} else null)
                }
                OutlinedTextField(type, { if (it.length <= 100) type = it },
                    Modifier.fillMaxWidth(), enabled = !preparing, singleLine = true,
                    label = { Text(stringResource(R.string.receipt_type)) })
                Text(stringResource(R.string.mail_hint), color = Muted)
            } else {
                Text(recipient.trim(), fontWeight = FontWeight.SemiBold)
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
