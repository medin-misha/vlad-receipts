package dev.vlad.receipts

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("ingest", Context.MODE_PRIVATE)
    private val gson = Gson()
    val account: String? get() = prefs.getString("account", null)
    var selectedClientId: Long
        get() = prefs.getLong("selectedClientId", 0L)
        set(value) = synchronized(lock) { prefs.edit { putLong("selectedClientId", value) } }

    private fun key(): SecretKey {
        val alias = "receipts.ingest"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun save(credentials: Credentials) = synchronized(lock) {
        require(credentials.valid())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(gson.toJson(credentials).toByteArray())
        check(prefs.edit().putString("auth", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putString("account", UUID.randomUUID().toString())
            .remove("clients").remove("selectedClientId").commit())
    }

    fun api(expected: String): IngestApi = synchronized(lock) {
        if (expected != account) throw ApiFailure(R.string.api_changed)
        val credentials = try {
            val bytes = Base64.decode(prefs.getString("auth", null), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            gson.fromJson(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8), Credentials::class.java)
        } catch (_: Exception) {
            throw ApiFailure(R.string.api_storage)
        }
        IngestApi(credentials, reserve = { upload ->
            synchronized(lock) {
                if (account != expected) throw ApiFailure(R.string.api_changed)
                window {
                    val until = reserve(System.currentTimeMillis(), upload)
                    if (until > 0) throw ApiFailure(R.string.api_limit, status = 429, retryAt = until)
                }
            }
        }, pause = { until -> synchronized(lock) { window { blockedUntil = maxOf(blockedUntil, until) } } })
    }

    private fun window(change: RequestWindow.() -> Unit) {
        val current = gson.fromJson(prefs.getString("limit", "{}"), RequestWindow::class.java)
        current.change()
        check(prefs.edit().putString("limit", gson.toJson(current)).commit())
    }

    fun cached() = gson.fromJson(prefs.getString("clients", "[]"), Array<ServerClient>::class.java).toList()

    fun refresh(expected: String): List<ServerClient> {
        val clients = api(expected).clients()
        cacheClients(expected, clients)
        return clients
    }

    fun cacheClients(expected: String, clients: List<ServerClient>) {
        val json = gson.toJson(clients)
        synchronized(lock) {
            if (expected != account) throw ApiFailure(R.string.api_changed)
            val editor = prefs.edit().putString("clients", json)
            val id = selectedClientId
            if (clients.none { it.id == id }) editor.remove("selectedClientId")
            check(editor.commit())
        }
        clientChanges.update { it + 1 }
    }

    companion object {
        private val lock = Any()
        val clientChanges = MutableStateFlow(0L)
    }
}
