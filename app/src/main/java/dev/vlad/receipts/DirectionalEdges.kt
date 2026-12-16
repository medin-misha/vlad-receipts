package dev.vlad.receipts

import kotlin.math.abs
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

internal data class DirectionalEdges(val x: Double, val y: Double, val energy: Double)

internal fun directionalEdges(gray: Mat): DirectionalEdges =
    SharpnessBuffers().use { it.directionalEdges(gray) }

internal fun SharpnessBuffers.directionalEdges(gray: Mat): DirectionalEdges {
    val count = gray.total().toInt()
    if (count == 0) return DirectionalEdges(0.0, 0.0, 0.0)
    if (values.size < count) values = FloatArray(count)
    val magnitudes = values
    val bins = histogram
    val output = gradient
    var energy = 0.0
    fun p99(dx: Int, dy: Int): Double {
        Imgproc.Sobel(gray, output, CvType.CV_32F, dx, dy, 3, .25, 0.0,
            Core.BORDER_DEFAULT or Core.BORDER_ISOLATED)
        output.get(0, 0, magnitudes)
        bins.fill(0)
        for (i in 0 until count) {
            val magnitude = abs(magnitudes[i])
            bins[(magnitude * 4).toInt()]++
            energy += magnitude * magnitude
        }
        var rank = count - count / 100
        for (bin in bins.indices) {
            rank -= bins[bin]
            if (rank <= 0) return bin * .25
        }
        error("Empty Sobel histogram")
    }
    val x = p99(1, 0)
    val y = p99(0, 1)
    return DirectionalEdges(x, y, energy / count)
}
