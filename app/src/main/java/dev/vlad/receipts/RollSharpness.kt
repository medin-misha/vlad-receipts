package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

private data class PrintDetail(val curvature: Double, val strength: Double, val crisp: Boolean) {
    // A very fine raster in the middle can give twice the curvature of coarser
    // but well resolved lettering. Require independent evidence of soft edges.
    fun softComparedTo(curve: Double, power: Double) =
        curvature < .60 * curve && strength < .70 * power && (!crisp || curvature < .60)
}

internal enum class RollDetail { INCONCLUSIVE, SOFT_END, SHARP }

internal fun blurryRollEnd(gray: IntArray, w: Int, h: Int, box: Paper) =
    rollDetail(gray, w, h, box) == RollDetail.SOFT_END

/** Compare the two ends independently with typical print on this same roll.
 * Gray is the existing detail sample. Stay inside the paper, away from its outline. */
internal fun rollDetail(
    gray: IntArray, w: Int, h: Int, box: Paper, qr: QrRegion? = QrRegion.find(gray, w, box)
): RollDetail {
    val length = maxOf(box.width, box.height)
    val width = minOf(box.width, box.height)
    if (!box.isLongRoll(w, h) || width < 48 || length < 400) return RollDetail.INCONCLUSIVE
    val along = if (box.height > box.width) w else 1
    val across = if (along == w) 1 else w
    val origin = box.top * w + box.left
    val inset = width / 6

    // Seven strips per third leave room for imprecise ends on the preview mask.
    fun detail(band: Int): PrintDetail? {
        val start = maxOf(length / 50, length * band / 21)
        val end = minOf(length - length / 50, length * (band + 1) / 21)
        var count = 0
        var crisp = 0
        var horizontal = 0L
        var vertical = 0L
        var laplacian = 0L
        for (row in start until end) {
            var i = origin + row * along + inset * across
            for (col in inset until width - inset) {
                val dx = gray[i - 1] - gray[i + 1]
                val dy = gray[i - w] - gray[i + w]
                val slope = maxOf(abs(dx), abs(dy))
                if (slope >= 16 && qr?.contains(i % w, i / w) != true) {
                    if (slope >= 42) {
                        val offset = if (abs(dx) >= abs(dy)) 3 else 3 * w
                        if (slope * 10 >= abs(gray[i - offset] - gray[i + offset]) * 7) crisp++
                    }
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
        return PrintDetail(laplacian / energy, energy / count, crisp * 5 >= count)
    }

    val middle = (7..13).mapNotNull(::detail)
    if (middle.size < 3) return RollDetail.INCONCLUSIVE
    val median = (middle.size - 1) / 2
    val curvature = middle.map { it.curvature }.sorted()[median]
    val strength = middle.map { it.strength }.sorted()[median]
    // Low contrast alone is common on thermal paper. Require spread-out edges too.
    val top = (0..6).map(::detail)
    val bottom = (14..20).map(::detail)
    fun soft(bands: List<PrintDetail?>) = bands.count { it?.softComparedTo(curvature, strength) == true } >= 2
    if (soft(top) || soft(bottom)) return RollDetail.SOFT_END

    // Skipping the second exposure requires positive evidence in all thirds,
    // including the outermost printed rows. Blank space is inconclusive.
    fun sharp(samples: List<PrintDetail>) = samples.size >= 4 &&
        samples.all { it.crisp && it.curvature >= .60 && !it.softComparedTo(curvature, strength) }
    return if (top.take(2).any { it != null } && bottom.takeLast(2).any { it != null } &&
        sharp(top.filterNotNull()) && sharp(middle) && sharp(bottom.filterNotNull())) RollDetail.SHARP
    else RollDetail.INCONCLUSIVE
}
