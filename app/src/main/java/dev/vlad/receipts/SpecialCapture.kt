package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.nio.ByteBuffer

internal enum class CaptureMode { NORMAL, LONG, STACK }

internal fun decodeSection(bytes: ByteArray, side: Int): Bitmap {
    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
    return Scan.bitmap(source, side)
}

/** A conservative stack can decline the pair. Keep the best single exposure in that case. */
internal fun focusPair(frames: List<ByteArray>): Pair<Scan, Boolean> {
    val first = decodeSection(frames.first(), 2560)
    val second = try {
        decodeSection(frames.last(), 2560)
    } catch (e: Exception) {
        first.recycle()
        throw e
    }
    val merged = stackFocus(first, second)
    if (merged != null) {
        first.recycle()
        second.recycle()
        return automaticScan(merged) to true
    }
    val best = bestShot(frames) {
        automaticScan(if (it === frames.first()) first else second)
    }
    return best to false
}
