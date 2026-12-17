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
    val scan = try {
        Scan.processAutomatic(bitmap, fromCamera = true, retainAnalysis = !reduced, sweep = sweep)
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    }
    return ShotCandidate(scan, if (reduced) jpeg else null, jpeg)
}

internal data class ExposurePlan(val retry: Boolean, val targets: List<FocusTarget> = emptyList())

/** Camera callbacks hand JPEGs to a single consumer in exposure order. */
internal class ShotPipeline(
    private val scope: CoroutineScope,
    sweep: FocusSweep? = null,
    fullDecode: (ByteBuffer) -> Scan = { assessJpeg(it, sweep, reduce = false).scan },
    assess: (ByteBuffer) -> ShotCandidate = { assessJpeg(it, null, reduce = true) }
) {
    private val plan = CompletableDeferred<ExposurePlan>()
    // One JPEG per planned half, or the initial shot and up to two adaptive retries.
    private val frames = Channel<ByteBuffer>(capacity = sweep?.targets?.size ?: 3)
    private val winner = Channel<Scan>(onUndeliveredElement = { it.release() })
    private val worker = scope.launch(photoWorker) {
        // A planned pair needs both originals for alignment. Decode the first while
        // the camera focuses on the other half and keep both until the comparison.
        var spare: Scan? = null
        try {
            val stack = mutableListOf<ByteBuffer>()
            val selected = selectShot({
                ensureActive()
                frames.receiveCatching().getOrNull()
            }, discard = { scan ->
                if (sweep == null || scan.quality == Quality.CLIPPED) scan.release()
                else {
                    spare?.release()
                    spare = scan
                }
            }) { bytes ->
                if (sweep != null) {
                    // A second full raster may not fit on a low-memory phone.
                    // Treat it like a failed exposure and keep the usable original.
                    return@selectShot try {
                        ShotCandidate(fullDecode(bytes))
                    } catch (error: OutOfMemoryError) {
                        throw IllegalStateException("Insufficient memory for focus pair", error)
                    }
                }
                val candidate = try {
                    assess(bytes)
                } catch (error: Exception) {
                    if (error !is CancellationException) plan.complete(ExposurePlan(true))
                    throw error
                }
                val scan = candidate.scan
                if (!plan.isCompleted) {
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
            val other = spare
            val output = when {
                scan.quality == Quality.CLIPPED -> scan
                other != null -> {
                    spare = null // adaptiveStack owns the second original from here.
                    adaptiveStack(scan, listOf({ other }), sweep)
                }
                stack.size > 1 -> adaptiveStack(scan, stack.filter { it !== selected.source }.map { jpeg ->
                    { fullDecode(jpeg.duplicate()) }
                })
                else -> scan
            }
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
