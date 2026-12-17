package dev.vlad.receipts

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal enum class ServerPage { Settings, Clients, Send, Queue }

internal class ServerModel(private val app: Application, private val scope: CoroutineScope) {
    private val store = ServerStore(app)
    var page by mutableStateOf<ServerPage?>(null)
    var clients by mutableStateOf<List<ServerClient>>(emptyList())
        private set
    var selected by mutableStateOf<ServerClient?>(null)
        private set
    var pickingClient by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<ApiFailure?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    val configured get() = store.account != null

    var sources by mutableStateOf<List<SourceFile>>(emptyList())
    var scans by mutableStateOf(false)
    var kind by mutableStateOf(DocumentKind.Receipt)
    var note by mutableStateOf("")
    var sendError by mutableStateOf<ApiFailure?>(null)
    var queue by mutableStateOf<List<PendingBatch>>(emptyList())
        private set
    var preparing by mutableStateOf(false)
        private set

    init {
        scope.launch {
            Outbox.changes.collectLatest {
                try {
                    queue = withContext(Dispatchers.IO) { app.outbox().all() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    sendError = ApiFailure(R.string.api_queue_error)
                }
            }
        }
        // A worker can refresh the directory after client_not_found while this screen is open.
        scope.launch {
            ServerStore.clientChanges.drop(1).collectLatest {
                val account = store.account
                val rows = withContext(Dispatchers.IO) { store.cached() }
                if (account == store.account) update(rows)
            }
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { app.resumeUploads() }
            } catch (_: Exception) {
                sendError = ApiFailure(R.string.api_queue_error)
            }
        }
    }

    fun open(receipts: List<Receipt> = emptyList(), pickClient: Boolean = false) {
        pickingClient = pickClient
        sources = receipts.map { SourceFile(it.uri, it.name, it.mimeType) }
        scans = sources.isNotEmpty()
        kind = DocumentKind.Receipt
        note = ""
        sendError = null
        page = when {
            !configured -> ServerPage.Settings
            selected != null && scans -> ServerPage.Send
            else -> ServerPage.Clients
        }
    }

    fun selectClient(id: Long) {
        val client = clients.find { it.id == id } ?: return
        store.selectedClientId = id
        selected = client
        if (pickingClient) page = null
    }

    fun importFiles(uris: List<Uri>) = prepare {
        val files = withContext(Dispatchers.IO) { uris.map { app.contentResolver.source(it) } }
        scans = false
        sources = files
        page = ServerPage.Send
    }

    private fun prepare(action: suspend () -> Unit) {
        if (preparing) return
        sendError = null
        preparing = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendError = e as? ApiFailure ?: ApiFailure(R.string.api_prepare_error)
            } finally {
                preparing = false
            }
        }
    }

    fun send() {
        val client = selected ?: return
        val account = store.account ?: return
        val files = sources
        val type = kind
        val message = note
        prepare {
            val parts = withContext(Dispatchers.IO) {
                app.outbox().prepare(account, client.identity(), type, message) { app.contentResolver.stage(it, files) }
            }
            sources = emptyList()
            note = ""
            kind = DocumentKind.Receipt
            page = ServerPage.Queue
            schedule(parts)
        }
    }

    private suspend fun schedule(parts: List<PendingBatch>, retry: Boolean = false) {
        try {
            withContext(Dispatchers.IO) { parts.forEach { app.schedule(it, followUp = retry) } }
        } catch (_: Exception) {
            sendError = ApiFailure(R.string.api_queue_error)
        }
    }

    suspend fun history(client: Long): List<BatchReport> = withContext(Dispatchers.IO) {
        store.api(checkNotNull(store.account)).history(client)
    }

    suspend fun status(client: Long, id: String, local: PendingBatch?): BatchReport = withContext(Dispatchers.IO) {
        val report = store.api(checkNotNull(store.account)).status(client, id)
        if (local != null && local.result != report) {
            val outbox = app.outbox()
            val current = outbox.find(local.group, local.id)
            if (current?.result?.id == id && current.result != report) {
                outbox.replace(current, listOf(current.copy(result = report)))
            }
        }
        report
    }

    fun retry(batch: PendingBatch) {
        val client = selected ?: return
        val account = store.account ?: return
        if (!batch.canRetryFor(client) || client !in clients) return
        prepare {
            val next = batch.copy(account = account, client = client.identity(), stopped = false, error = "", retryAt = 0)
            withContext(Dispatchers.IO) { app.outbox().replace(batch, listOf(next)) }
            schedule(listOf(next), retry = true)
        }
    }

    fun back() {
        if (saving || preparing) return
        sendError = null
        page = when (page) {
            ServerPage.Settings -> if (configured) ServerPage.Clients else null
            ServerPage.Queue -> ServerPage.Clients
            ServerPage.Send -> if (scans) null else ServerPage.Clients
            else -> null
        }
    }

    private fun update(rows: List<ServerClient>) {
        clients = rows
        val id = store.selectedClientId
        selected = rows.find { it.id == id }
    }

    private var sync: Job? = null
    fun refresh() {
        val account = store.account ?: return
        if (refreshing || saving || preparing) return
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
        if (saving || preparing) return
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
