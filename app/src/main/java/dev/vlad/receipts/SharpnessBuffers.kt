package dev.vlad.receipts

import java.io.Closeable
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble

/** One synchronous pass over the tiles or words in a photo owns these buffers. */
internal class SharpnessBuffers : Closeable {
    private val owned = ArrayList<Mat>(4)
    private fun <T : Mat> T.keep() = apply { owned.add(this) }

    // OpenCV reuses storage for matching shapes and resizes for a different tile.
    // Allocate on demand so a pass with no usable words needs no native objects.
    val gradient by lazy(LazyThreadSafetyMode.NONE) { Mat().keep() }
    val laplacian by lazy(LazyThreadSafetyMode.NONE) { Mat().keep() }
    val mean by lazy(LazyThreadSafetyMode.NONE) { MatOfDouble().keep() }
    val stdDev by lazy(LazyThreadSafetyMode.NONE) { MatOfDouble().keep() }
    val sigma = DoubleArray(1)
    var values = FloatArray(0)
    // A scaled 3×3 Sobel derivative of 8-bit pixels changes in steps of 0.25.
    val histogram = IntArray(255 * 4 + 1)

    override fun close() {
        owned.forEach { it.release() }
    }
}
