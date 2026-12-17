package dev.vlad.receipts

import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A timeout may leave a native decode finishing while the camera starts another burst.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val photoWorker = Dispatchers.Default.limitedParallelism(1)

/** Rank full-frame samples at the text-zone resolution before touching a large raster. */
private fun assessJpeg(jpeg: ByteBuffer, sweep: FocusSweep?, reduce: Boolean): ShotCandidate {
    var reduced = false
    val source = ImageDecoder.createSource(jpeg.duplicate())
    val bitmap = Scan.bitmap(source, native = OpenCvRuntime.available) { side ->
        reduced = reduce && side > TEXT_SIZE
        if (reduced) TEXT_SIZE else side
    }
    // At or below the cap this is already the final image, including its OCR sample.
    val scan = Scan.processAutomatic(bitmap, fromCamera = true, retainAnalysis = !reduced, sweep = sweep)
    return ShotCandidate(scan, if (reduced) jpeg else null, jpeg)
}

internal data class ExposurePlan(val retry: Boolean, val targets: List<FocusTarget> = emptyList())

/** Camera callbacks hand JPEGs to a single consumer in exposure order. */
internal class ShotPipeline(
    private val scope: CoroutineScope,
    sweep: FocusSweep? = null,
    fullDecode: (ByteBuffer) -> Scan = { assessJpeg(it, sweep, reduce = false).scan },
    assess: (ByteBuffer) -> ShotCandidate = { assessJpeg(it, sweep, reduce = true) }
) {
    private val plan = CompletableDeferred<ExposurePlan>()
    // One JPEG per planned half, or the initial shot and up to two adaptive retries.
    private val frames = Channel<ByteBuffer>(capacity = sweep?.targets?.size ?: 3)
    private val winner = Channel<Scan>(onUndeliveredElement = { it.release() })
    private val worker = scope.launch(photoWorker) {
        try {
            val stack = mutableListOf<ByteBuffer>()
            val selected = selectShot({
                ensureActive()
                frames.receiveCatching().getOrNull()
            }) { bytes ->
                val candidate = try {
                    assess(bytes)
                } catch (error: Exception) {
                    if (error !is CancellationException) plan.complete(ExposurePlan(true))
                    throw error
                }
                val scan = candidate.scan
                if (sweep != null) {
                    if (scan.quality != Quality.CLIPPED) stack.add(bytes)
                } else if (!plan.isCompleted) {
                    val targets = scan.refocus
                    if (targets.isNotEmpty()) stack.add(bytes)
                    plan.complete(ExposurePlan(targets.isNotEmpty() || scan.quality != Quality.CLEAR ||
                        scan.score <= 0.0, targets))
                } else if (stack.isNotEmpty() && scan.quality != Quality.CLIPPED) stack.add(bytes)
                candidate
            }
            val scan = if (selected.original == null) selected.scan else {
                // A tiny receipt may fail at preview scale alone. Always recheck the
                // winner at the capture resolution, and never publish the preview.
                selected.scan.release()
                ensureActive()
                fullDecode(selected.original)
            }
            val output = if (stack.size > 1 && scan.quality != Quality.CLIPPED) {
                adaptiveStack(scan, stack.filter { it !== selected.source }, fullDecode, sweep)
            } else scan
            // The channel releases the winner if cancellation interrupts the transfer.
            winner.send(output)
        } catch (error: Exception) {
            winner.close(error)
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
    fun assessFirst(jpeg: ByteBuffer, decision: (ExposurePlan) -> Unit) {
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
