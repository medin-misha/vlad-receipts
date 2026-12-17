package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

private data class PrintDetail(val curvature: Double, val strength: Double)

/** Compare the two ends independently with typical print on this same roll.
 * Gray is the existing detail sample. Stay inside the paper, away from its outline. */
internal fun blurryRollEnd(gray: IntArray, w: Int, h: Int, box: Paper): Boolean {
    val length = maxOf(box.width, box.height)
    val width = minOf(box.width, box.height)
    if (!box.isLongRoll(w, h) || width < 48 || length < 400) return false
    val along = if (box.height > box.width) w else 1
    val across = if (along == w) 1 else w
    val origin = box.top * w + box.left
    val inset = width / 6

    // Seven strips per third leave room for imprecise ends on the preview mask.
    fun detail(band: Int): PrintDetail? {
        val start = maxOf(length / 50, length * band / 21)
        val end = minOf(length - length / 50, length * (band + 1) / 21)
        var count = 0
        var horizontal = 0L
        var vertical = 0L
        var laplacian = 0L
        for (row in start until end) {
            var i = origin + row * along + inset * across
            for (col in inset until width - inset) {
                val dx = gray[i - 1] - gray[i + 1]
                val dy = gray[i - w] - gray[i + w]
                if (maxOf(abs(dx), abs(dy)) >= 16) {
                    val lap = 4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
                    horizontal += dx * dx
                    vertical += dy * dy
                    laplacian += lap * lap
                    count++
                }
                i += across
            }
        }
        // Blank margins, rules and parallel barcode strokes are poor focus references.
        if (count < maxOf(24, (end - start) * (width - 2 * inset) / 100) ||
            minOf(horizontal, vertical) < .14 * maxOf(horizontal, vertical)) return null
        val energy = (horizontal + vertical).toDouble()
        return PrintDetail(laplacian / energy, energy / count)
    }

    val middle = (7..13).mapNotNull(::detail)
    if (middle.size < 3) return false
    val median = (middle.size - 1) / 2
    val curvature = middle.map { it.curvature }.sorted()[median]
    val strength = middle.map { it.strength }.sorted()[median]
    // Low contrast alone is common on thermal paper. Require spread-out edges too.
    fun soft(bands: IntRange) = bands.count {
        val sample = detail(it) ?: return@count false
        sample.curvature < .60 * curvature && sample.strength < .70 * strength
    } >= 2
    return soft(0..6) || soft(14..20)
}
