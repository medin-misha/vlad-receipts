package dev.vlad.receipts

import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import org.opencv.core.Mat
import kotlin.math.abs
import kotlin.math.roundToInt

/** The OCR image and gray have the same orientation but may differ in size. */
internal fun criticalLinesBlurry(gray: Mat, lines: List<Text.Line>, width: Int, height: Int): Boolean {
    val sx = gray.cols().toDouble() / width
    val sy = gray.rows().toDouble() / height
    fun Rect.region(text: String) = CriticalRegion(text, left, top, right, bottom).scaled(sx, sy)
    val regions = lines.flatMap { line ->
        // A crisp product name or TOTAL label can hide a smeared price across the gutter.
        val words = line.elements.mapNotNull { it.boundingBox?.region(it.text) }
        words.ifEmpty { listOfNotNull(line.boundingBox?.region(line.text)) }
    }
    val smallHeight = maxOf(14, maxOf(gray.rows(), gray.cols()) / 75)
    return SharpnessBuffers().use { buffers ->
        criticalRegionsBlurry(regions, smallHeight) { box ->
            // Include the ends of strokes even when OCR crops tightly against the ink.
            val top = maxOf(0, box.top - 3)
            val bottom = minOf(gray.rows(), box.bottom + 3)
            val left = maxOf(0, box.left - 3)
            val right = minOf(gray.cols(), box.right + 3)
            if (right - left < 16 || bottom - top < 10) return@criticalRegionsBlurry StrokeBlur.NONE
            val crop = gray.submat(top, bottom, left, right)
            try {
                strokeBlur(buffers.directionalEdges(crop), buffers.laplacianVariance(crop))
            } finally {
                crop.release()
            }
        }
    }
}

internal data class CriticalRegion(
    val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    val height get() = bottom - top

    fun scaled(x: Double, y: Double) = if (x == 1.0 && y == 1.0) this else CriticalRegion(
        text, (left * x).roundToInt(), (top * y).roundToInt(),
        (right * x).roundToInt(), (bottom * y).roundToInt()
    )

    // ML Kit may split the label and amount into separate text blocks.
    fun sameRow(other: CriticalRegion) =
        abs((top + bottom) - (other.top + other.bottom)) <= minOf(height, other.height)
}

internal fun criticalRegionsBlurry(
    regions: List<CriticalRegion>,
    smallHeight: Int,
    measure: (CriticalRegion) -> StrokeBlur
): Boolean {
    val totals = regions.filter { ReceiptText.total.containsMatchIn(it.text) }
    var first: CriticalRegion? = null
    for (box in regions) {
        if (box.height < 8 || box.right - box.left < 14) continue
        val date = ReceiptText.date.containsMatchIn(box.text)
        val price = !date && ReceiptText.amount.containsMatchIn(box.text)
        val finePrint = box.height <= smallHeight && box.text.count { it.isLetterOrDigit() } >= 4
        if (!date && !price && !finePrint && box !in totals) continue
        val blur = measure(box)
        if (blur == StrokeBlur.NONE) continue
        if (blur == StrokeBlur.SEVERE && price && totals.any(box::sameRow)) return true
        val previous = first
        if (previous != null && !previous.sameRow(box)) return true
        if (previous == null) first = box
    }
    return false
}

internal enum class StrokeBlur { NONE, MODERATE, SEVERE }

internal fun strokeBlur(edges: DirectionalEdges, variance: Double): StrokeBlur {
    val weak = minOf(edges.x, edges.y)
    val strong = maxOf(edges.x, edges.y)
    // Blank paper, noise and isolated ruling lines give no reliable text measurement.
    if (edges.energy < 60 || strong < 20 || weak < 5) return StrokeBlur.NONE

    // Motion suppresses one derivative even when the other axis stays sharp.
    // Both variance and gradient energy scale with the square of print contrast.
    return when {
        weak < 42 && weak < strong * .32 -> StrokeBlur.SEVERE
        strong < 55 && variance < edges.energy * .05 -> StrokeBlur.SEVERE
        weak < 42 && weak < strong * .42 -> StrokeBlur.MODERATE
        strong < 55 && variance < edges.energy * .07 -> StrokeBlur.MODERATE
        else -> StrokeBlur.NONE
    }
}
