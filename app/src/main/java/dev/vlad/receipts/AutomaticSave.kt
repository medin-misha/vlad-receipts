package dev.vlad.receipts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

internal sealed interface AutomaticSave {
    data object Unreadable : AutomaticSave
    data object Duplicate : AutomaticSave
    data class Saved(val signature: ReceiptText.Signature) : AutomaticSave
}

internal class ReceiptSaveFailure(cause: Exception) : Exception(cause)

/**
 * The archive worker owns the pending file from creation to publication or rollback.
 * Never hand its handle across a cancellable suspension. The scope also joins the
 * writer on rejection, so the caller may safely release the shared bitmap on return.
 */
internal suspend fun saveAutomatic(
    archive: CoroutineDispatcher,
    previous: ReceiptText.Signature?,
    read: suspend () -> ReceiptText.Signature?,
    write: suspend (beforePublish: suspend () -> Unit) -> Unit,
    accepted: () -> Unit
): AutomaticSave = supervisorScope {
    val approval = CompletableDeferred<Unit>()
    // A speculative write failure must not mask a duplicate or an OCR failure.
    val writer = async(archive) {
        write {
            approval.await()
            ensureActive()
        }
    }
    try {
        val signature = read() ?: return@supervisorScope AutomaticSave.Unreadable
        if (previous?.sameAs(signature) == true) return@supervisorScope AutomaticSave.Duplicate
        ensureActive()
        accepted()
        approval.complete(Unit)
        try {
            writer.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw ReceiptSaveFailure(error)
        }
        AutomaticSave.Saved(signature)
    } finally {
        writer.cancel()
    }
}
