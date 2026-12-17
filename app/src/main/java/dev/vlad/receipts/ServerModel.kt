package dev.vlad.receipts

import android.app.Application
import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal enum class ServerPage { Settings, Clients }

internal class ServerModel(private val app: Application, private val scope: CoroutineScope) {
    private val store = ServerStore(app)
    var page by mutableStateOf<ServerPage?>(null)
    var clients by mutableStateOf<List<ServerClient>>(emptyList())
        private set
    var selected by mutableStateOf<ServerClient?>(null)
    var refreshing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<ApiFailure?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    val configured get() = store.account != null

    fun open() {
        page = if (configured) ServerPage.Clients else ServerPage.Settings
    }

    fun back() {
        if (saving) return
        page = when (page) {
            ServerPage.Settings -> if (configured) ServerPage.Clients else null
            else -> null
        }
    }

    private fun update(rows: List<ServerClient>) {
        clients = rows
        selected = rows.find { it.id == selected?.id }
    }

    private var sync: Job? = null
    fun refresh() {
        val account = store.account ?: return
        if (refreshing || saving) return
        refreshing = true
        sync = scope.launch {
            try {
                update(withContext(Dispatchers.IO) { store.cached() })
                update(withContext(Dispatchers.IO) { store.refresh(account) })
                failure = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.asFailure()
            } finally {
                refreshing = false
            }
        }
    }

    fun save(credentials: Credentials) {
        if (saving) return
        saving = true
        scope.launch {
            sync?.cancelAndJoin()
            try {
                withContext(Dispatchers.IO) { store.save(credentials) }
                update(emptyList())
                failure = null
                page = ServerPage.Clients
            } catch (_: Exception) {
                failure = ApiFailure(R.string.api_storage)
            } finally {
                saving = false
            }
            if (page == ServerPage.Clients) refresh()
        }
    }
}
