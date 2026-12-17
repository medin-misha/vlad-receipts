package dev.vlad.receipts

import org.opencv.core.CvType
import org.opencv.core.Mat

internal data class ZoneQuality(val blurry: Boolean, val score: Double)

/** Frame luminance with the longer edge at most 1700 px, after Sharpness.check. */
internal fun zoneQuality(
    gray: Mat, focus: AdaptiveFocus? = null, area: ReceiptDetector.Paper? = null
): ZoneQuality {
    require(!gray.empty() && gray.type() == CvType.CV_8UC1)
    // Skip the outer edges of the frame. A narrow roll may need just one column.
    fun cuts(size: Int, start: Int): IntArray {
        val margin = size / 20
        val count = ((size + 90) / 180).coerceIn(1, 8)
        return IntArray(count + 1) { start + margin + it * (size - 2 * margin) / count }
    }

    val x = cuts(area?.width ?: gray.cols(), area?.left ?: 0)
    val y = cuts(area?.height ?: gray.rows(), area?.top ?: 0)
    val zones = TextZones()
    SharpnessBuffers().use { buffers ->
        for (row in 0 until y.lastIndex) for (col in 0 until x.lastIndex) {
            val tile = gray.submat(y[row], y[row + 1], x[col], x[col + 1])
            try {
                val edges = buffers.directionalEdges(tile)
                val laplacian = buffers.laplacianVariance(tile)
                val soft = zones.add(edges, laplacian)
                focus?.add((x[col] + x[col + 1]) / (2f * gray.cols()),
                    (y[row] + y[row + 1]) / (2f * gray.rows()), zoneScore(edges, laplacian), soft)
            } finally {
                tile.release()
            }
        }
    }
    return zones.quality()
}

/** Higher is better, on a 0..100 scale. Zero means there is no reliable text sample. */
internal fun zoneScore(edges: DirectionalEdges, laplacian: Double): Double {
    val weak = minOf(edges.x, edges.y)
    val strong = maxOf(edges.x, edges.y)
    if (strong < 22 || weak < 10 || edges.energy < 32) return 0.0
    // Rules and barcodes have either almost no cross strokes or dense parallel edges.
    if (weak < .12 * strong || (weak < .5 * strong && edges.energy > .25 * strong * strong)) {
        return 0.0
    }
    // Normalize curvature by gradient energy so dense print has no automatic advantage.
    val detail = laplacian / (laplacian + .16 * edges.energy)
    return 100 * weak / (weak + 42) * (.6 + .4 * detail)
}

internal class TextZones {
    private val scores = ArrayList<Double>()
    private var weakX = 0
    private var weakY = 0
    private var soft = 0

    fun add(edges: DirectionalEdges, laplacian: Double): Boolean {
        val score = zoneScore(edges, laplacian)
        if (score == 0.0) return false
        scores.add(score)
        val weak = minOf(edges.x, edges.y)
        val strong = maxOf(edges.x, edges.y)
        if (weak < 45 && weak < .40 * strong) {
            if (edges.x < edges.y) weakX++ else weakY++
        } else if (strong < 48 && weak < 38 && laplacian < .18 * edges.energy) {
            soft++
            return true
        }
        return false
    }

    fun quality(): ZoneQuality {
        val n = scores.size
        if (n == 0) return ZoneQuality(false, 0.0)
        // A single logo or barcode fragment should not veto the whole receipt.
        val aligned = maxOf(weakX, weakY)
        val motion = aligned >= 3 && aligned * 2 >= n
        val defocus = soft >= 2 && soft * 4 >= n
        // Rank by the lower quartile and median so sharp headings cannot hide soft prices.
        scores.sort()
        val score = (scores[(n - 1) / 4] + scores[(n - 1) / 2]) / 2
        return ZoneQuality(motion || defocus, score)
    }
}
