package dev.vlad.receipts

import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A timeout may leave a native decode finishing while the camera starts another burst.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val photoWorker = Dispatchers.Default.limitedParallelism(1)

/** Camera callbacks hand JPEGs to a single consumer in exposure order. */
internal class ShotPipeline(
    scope: CoroutineScope,
    decode: (ByteBuffer) -> Scan = {
        Scan.decode(ImageDecoder.createSource(it), fromCamera = true, automatic = true, retainAnalysis = true)
    }
) {
    private val frames = Channel<ByteBuffer>(capacity = 2)
    private val winner = Channel<Scan>(onUndeliveredElement = { it.release() })
    private val worker = scope.launch(photoWorker) {
        try {
            val scan = selectShot({
                ensureActive()
                frames.receiveCatching().getOrNull()
            }, decode)
            // Rendezvous transfers ownership directly to finish(). The channel
            // releases the winner if cancellation interrupts that transfer.
            winner.send(scan)
        } catch (error: Exception) {
            winner.close(error)
        }
    }

    init {
        worker.invokeOnCompletion { cause ->
            frames.cancel()
            winner.close(cause)
        }
    }

    fun offer(jpeg: ByteBuffer) {
        // There are at most two frames. A late callback on a closed burst is harmless.
        frames.trySend(jpeg)
    }

    /** Called once after both capture attempts. The caller owns the returned Scan. */
    suspend fun finish(): Scan {
        frames.close()
        try {
            return winner.receive()
        } finally {
            cancel()
        }
    }

    fun cancel() {
        worker.cancel()
        frames.cancel()
        winner.cancel()
    }
}
