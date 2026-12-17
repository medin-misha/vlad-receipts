package dev.vlad.receipts

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.JsonParseException

internal class MailPresetStore(private val preferences: SharedPreferences) {
    private val gson = Gson()

    fun list(): Map<String, MailFields> = preferences.all.mapNotNull { (name, value) ->
        try {
            gson.fromJson(value as? String, MailFields::class.java)?.let { name to it }
        } catch (_: JsonParseException) {
            null
        }
    }.toMap().toSortedMap()

    fun save(name: String, fields: MailFields) {
        require(name.isNotBlank())
        preferences.edit { putString(name.trim(), gson.toJson(fields.trimmed())) }
    }

    fun delete(name: String) {
        preferences.edit { remove(name) }
    }
}

@Composable
internal fun MailPresets(fields: MailFields, enabled: Boolean, valid: Boolean, change: (MailFields) -> Unit) {
    val context = LocalContext.current
    val store = remember { MailPresetStore(context.getSharedPreferences("mail_presets", Context.MODE_PRIVATE)) }
    var presets by remember { mutableStateOf<Map<String, MailFields>>(store.list()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ choosing = true }, Modifier.weight(1f), enabled = enabled) {
            Text(stringResource(R.string.mail_presets))
        }
        TextButton({ saving = true }, Modifier.weight(1f),
            enabled = enabled && (valid || fields.recipient.isBlank()) && fields.trimmed() != MailFields()) {
            Text(stringResource(R.string.mail_save_preset))
        }
    }

    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.mail_presets)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (presets.isNotEmpty()) {
                    Text(stringResource(R.string.mail_saved_presets), color = Pine, fontWeight = FontWeight.SemiBold)
                    presets.forEach { (key, preset) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable {
                                name = key
                                change(preset)
                                choosing = false
                            }.heightIn(min = 52.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                                Text(key, color = Ink, fontWeight = FontWeight.SemiBold)
                                if (preset.recipient.isNotEmpty()) Text(preset.recipient, color = Muted)
                            }
                            RoundAction(Symbol.Delete, stringResource(R.string.mail_delete_preset, key),
                                { deleting = key }, background = Paper)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                }
                Text(stringResource(R.string.mail_category_presets), color = Pine, fontWeight = FontWeight.SemiBold)
                for (id in listOf(R.string.mail_travel, R.string.mail_fuel, R.string.mail_supplies)) {
                    val category = stringResource(id)
                    TextButton({
                        change(fields.copy(category = category))
                        choosing = false
                    }, Modifier.fillMaxWidth()) { Text(category, Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = { TextButton({ choosing = false }) { Text(stringResource(R.string.close)) } },
        dismissButton = {
            TextButton({ name = ""; change(MailFields()); choosing = false }) {
                Text(stringResource(R.string.mail_clear))
            }
        }
    )
    deleting?.let { key ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.mail_delete_preset, key)) },
            confirmButton = {
                TextButton({
                    store.delete(key)
                    presets = store.list()
                    if (name == key) name = ""
                    deleting = null
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (saving) {
        val replace = name.trim() in presets
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text(stringResource(R.string.mail_save_preset)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(name, { if (it.length <= 60) name = it }, singleLine = true,
                        label = { Text(stringResource(R.string.mail_preset_name)) })
                    Text(if (replace) stringResource(R.string.mail_replace_preset, name.trim())
                        else stringResource(R.string.mail_preset_info))
                }
            },
            confirmButton = {
                TextButton({
                    store.save(name, fields)
                    presets = store.list()
                    saving = false
                }, enabled = name.isNotBlank()) {
                    Text(stringResource(if (replace) R.string.mail_replace else R.string.save))
                }
            },
            dismissButton = { TextButton({ saving = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}
