package dev.vlad.receipts

import kotlinx.coroutines.CancellationException

private val shotOrder = compareBy<Scan>({ it.quality == Quality.CLEAR }, { it.score })

internal fun bestShot(frames: List<ByteArray>, decode: (ByteArray) -> Scan): Scan {
    val iterator = frames.iterator()
    return selectShot({ if (iterator.hasNext()) iterator.next() else null }, decode = decode)
}

/** Both the live burst and the manual paths use the same ordering and tie-break. */
internal inline fun <T : Any> selectShot(
    nextFrame: () -> T?, discard: (Scan) -> Unit = Scan::release, decode: (T) -> Scan
): Scan {
    var best: Scan? = null
    var failure: Exception? = null
    try {
        while (true) {
            val frame = nextFrame() ?: break
            val candidate = try {
                decode(frame)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
                continue
            }
            val previous = best
            if (previous == null || shotOrder.compare(candidate, previous) > 0) {
                if (previous != null) discard(previous)
                best = candidate
            } else {
                discard(candidate)
            }
        }
        return best?.also { best = null } ?: throw (failure ?: IllegalArgumentException("No frames"))
    } finally {
        // Also runs when a burst is cancelled while waiting for the next JPEG.
        best?.release()
    }
}
