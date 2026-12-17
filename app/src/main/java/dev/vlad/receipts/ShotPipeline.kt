package dev.vlad.receipts

import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A timeout may leave a native decode finishing while the camera starts another burst.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val photoWorker = Dispatchers.Default.limitedParallelism(1)

/** One JPEG for an ordinary receipt, at most two for a long roll.
 * Keep the original for saving or alignment and reuse its quality assessment. */
private fun decodeJpeg(jpeg: ByteBuffer, sweep: FocusSweep?): Scan {
    val source = ImageDecoder.createSource(jpeg.duplicate())
    val bitmap = Scan.bitmap(source, native = OpenCvRuntime.available)
    return try {
        Scan.processAutomatic(bitmap, fromCamera = true, retainAnalysis = true, sweep = sweep)
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    }
}

/** Camera callbacks hand JPEGs to a single consumer in exposure order. */
internal class ShotPipeline(
    private val scope: CoroutineScope,
    sweep: FocusSweep? = null,
    fullDecode: (ByteBuffer) -> Scan = { decodeJpeg(it, sweep) }
) {
    private val plan = CompletableDeferred<FocusTarget?>()
    private val frames = Channel<ByteBuffer>(capacity = 2)
    private val winner = Channel<Scan>(onUndeliveredElement = { it.release() })
    private val worker = scope.launch(photoWorker) {
        // A planned pair needs both originals for alignment. Decode the first while
        // the camera focuses on the other half and keep both until the comparison.
        var spare: Scan? = null
        var mergePair = sweep != null
        try {
            val scan = selectShot({
                ensureActive()
                frames.receiveCatching().getOrNull()
            }, discard = { scan ->
                if (!mergePair || scan.quality == Quality.CLIPPED) scan.release()
                else {
                    spare?.release()
                    spare = scan
                }
            }) { bytes ->
                val decoded = try {
                    fullDecode(bytes)
                } catch (error: OutOfMemoryError) {
                    plan.complete(null)
                    throw IllegalStateException("Insufficient memory for photo", error)
                } catch (error: Exception) {
                    plan.complete(null)
                    throw error
                }
                // A weak score alone says nothing about paper length. A rejected
                // single shot goes through the normal failure and retry cycle.
                if (!plan.isCompleted) {
                    if (decoded.refocus != null) mergePair = true
                    plan.complete(decoded.refocus)
                }
                decoded
            }
            val other = spare
            val output = if (other != null && scan.quality != Quality.CLIPPED) {
                spare = null
                adaptiveStack(scan, other, sweep)
            } else scan
            // The channel releases the winner if cancellation interrupts the transfer.
            winner.send(output)
        } catch (error: Exception) {
            winner.close(error)
        } finally {
            spare?.release()
        }
    }

    init {
        worker.invokeOnCompletion { cause ->
            plan.cancel()
            frames.cancel()
            winner.close(cause)
        }
    }

    /** Return the decision to the camera owner (viewModelScope runs on main). */
    fun assessFirst(jpeg: ByteBuffer, decision: (FocusTarget?) -> Unit) {
        offer(jpeg)
        scope.launch {
            val result = plan.await()
            if (worker.isActive) decision(result)
        }
    }

    fun offer(jpeg: ByteBuffer) {
        // A late callback on a closed burst is harmless.
        frames.trySend(jpeg)
    }

    /** Called once after the last capture attempt. The caller owns the returned Scan. */
    suspend fun finish(): Scan {
        frames.close()
        try {
            return winner.receive()
        } finally {
            cancel()
        }
    }

    fun cancel() {
        plan.cancel()
        worker.cancel()
        frames.cancel()
        winner.cancel()
    }
}
