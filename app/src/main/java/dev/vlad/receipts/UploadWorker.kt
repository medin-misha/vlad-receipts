package dev.vlad.receipts

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal fun Context.schedule(batch: PendingBatch, followUp: Boolean = false) {
    val request = OneTimeWorkRequestBuilder<UploadWorker>()
        .setInputData(workDataOf("group" to batch.group, "id" to batch.id))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInitialDelay((batch.retryAt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
    val policy = if (followUp) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
    WorkManager.getInstance(this).enqueueUniqueWork("upload-${batch.id}", policy, request).result.get()
}

internal fun Context.resumeUploads() {
    val store = ServerStore(this)
    store.outbox(store.account ?: return).all().filter { it.result == null && !it.stopped }.forEach { schedule(it) }
}

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object { private val slots = Semaphore(2) }

    override suspend fun doWork(): Result = slots.withPermit {
        withContext(Dispatchers.IO) {
            try {
                deliver(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Storage or scheduling failed. The manifest still owns the original UUID.
                Result.retry()
            }
        }
    }

    private fun deliver(context: Context): Result {
        val store = ServerStore(context)
        val session = store.account ?: return Result.success()
        val queue = store.outbox(session)
        val group = checkNotNull(inputData.getString("group"))
        val id = checkNotNull(inputData.getString("id"))
        val batch = queue.find(group, id)
        if (batch == null) {
            // Recover if the process died just after a split.
            context.resumeUploads()
            return Result.success()
        }
        if (batch.stopped || batch.result != null) return Result.success()
        if (batch.retryAt > System.currentTimeMillis()) {
            context.schedule(batch, followUp = true)
            return Result.success()
        }
        val report = try {
            store.api(batch.account).upload(batch, queue.directory(batch))
        } catch (e: Exception) {
            val failure = e.asFailure()
            if (failure.status == 413 && batch.files.size > 1) {
                val parts = batch.split()
                queue.replace(batch, parts)
                parts.forEach { context.schedule(it) }
                return Result.success()
            }
            if (failure.status == 404 && failure.code == "client_not_found") {
                runCatching { store.refresh(batch.account) }
            }
            val message = listOf(context.getString(failure.label), failure.detail)
                .filter(String::isNotBlank).joinToString("\n")
            val next = batch.copy(error = message, stopped = !failure.temporary, retryAt = failure.retryAt)
            queue.replace(batch, listOf(next))
            if (failure.status == 429) {
                context.schedule(next, followUp = true)
                return Result.success()
            }
            return if (failure.temporary) Result.retry() else Result.success()
        }
        queue.replace(batch, listOf(batch.copy(result = report, error = "", retryAt = 0)))
        return Result.success()
    }
}
