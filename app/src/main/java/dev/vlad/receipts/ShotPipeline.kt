package dev.vlad.receipts

import android.graphics.ImageDecoder
import android.os.SystemClock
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

/** One JPEG for an ordinary receipt, three for a long roll.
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
    scope: CoroutineScope,
    sweep: FocusSweep? = null,
    private val debug: CameraDebugLog? = null,
    fullDecode: ((ByteBuffer) -> Scan)? = null
) {
    private val plan = CompletableDeferred<FocusSweep?>()
    private val frames = Channel<ByteBuffer>(capacity = FocusSweep.AREAS)
    private val winner = Channel<Scan>(onUndeliveredElement = { it.release() })
    private val worker = scope.launch(photoWorker) {
        var sequence = sweep
        val donors = ArrayList<Scan>(FocusSweep.AREAS - 1)
        try {
            val scan = selectShot({
                ensureActive()
                frames.receiveCatching().getOrNull()
            }, discard = { scan ->
                if (sequence == null || scan.quality == Quality.CLIPPED) scan.release()
                else {
                    // Only the best original needs to retain its OCR samples.
                    scan.takeAnalysis()?.close()
                    scan.detail = null
                    donors.add(scan)
                }
            }) { bytes ->
                val started = SystemClock.elapsedRealtime()
                val decoded = try {
                    fullDecode?.invoke(bytes) ?: decodeJpeg(bytes, sequence)
                } catch (error: OutOfMemoryError) {
                    plan.complete(null)
                    throw IllegalStateException("Insufficient memory for photo", error)
                } catch (error: Exception) {
                    plan.complete(null)
                    throw error
                }
                debug?.record("JPEG decode + quality ${SystemClock.elapsedRealtime() - started} ms " +
                    "result=${decoded.quality} score=${decoded.score.toInt()} " +
                    "blur=${decoded.blurSource} sharpRoll=${decoded.sharpRoll}")
                if (!plan.isCompleted) {
                    sequence = sweep ?: decoded.lateSweep
                    plan.complete(sequence)
                }
                decoded
            }
            val areas = sequence
            val output = if (areas != null && donors.isNotEmpty() && scan.quality != Quality.CLIPPED) {
                val started = SystemClock.elapsedRealtime()
                adaptiveStack(scan, donors, areas, checkFrame = sweep == null).also {
                    debug?.record("Stack ${SystemClock.elapsedRealtime() - started} ms merged=${it !== scan}")
                }
            } else scan
            // The channel releases the winner if cancellation interrupts the transfer.
            winner.send(output)
        } catch (error: Exception) {
            winner.close(error)
        } finally {
            donors.forEach { it.release() }
        }
    }

    init {
        worker.invokeOnCompletion { cause ->
            plan.cancel()
            frames.cancel()
            winner.close(cause)
        }
    }

    suspend fun assessFirst(jpeg: ByteBuffer): FocusSweep? {
        offer(jpeg)
        return plan.await()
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
