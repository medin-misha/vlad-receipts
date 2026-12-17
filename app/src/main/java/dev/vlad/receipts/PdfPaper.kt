package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.roundToInt

/** Geometry is measured on a small copy. The PDF still reads the original pixels. */
internal class PdfPaper(gray: IntArray, w: Int, h: Int, width: Int, height: Int) {
    val bounds: Paper
    val warp: ReceiptWarp?
    private val darken: IntArray

    init {
        val sheet = ReceiptDetector().find(gray, w, h)
        val box = sheet ?: Paper(0, 0, w, h)
        val inside = IntArray(256)
        val rim = IntArray(256)
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) inside[gray[y * w + x]]++
            rim[gray[y * w + maxOf(0, box.left - 1)]]++
            rim[gray[y * w + minOf(w - 1, box.right)]]++
        }
        for (x in box.left until box.right) {
            rim[gray[maxOf(0, box.top - 1) * w + x]]++
            rim[gray[minOf(h - 1, box.bottom) * w + x]]++
        }
        val paper = percentile(inside, box.width * box.height * 4 / 5)
        val table = percentile(rim, box.width + box.height)
        // The extra 20% is relative to the paper. Fade it out in the highlights.
        darken = IntArray(256) { luma ->
            val gap = (paper - luma).coerceAtLeast(0)
            (gap * minOf(1.0, gap / 64.0) * .20).roundToInt()
        }

        // A stitched roll can have two open ends. Only infer its bounds when
        // there are opposing margins along most of the other two sides.
        val rimSize = 2 * (box.width + box.height)
        val rimSpread = percentile(rim, rimSize * 3 / 4) - percentile(rim, rimSize / 4)
        val crop = when {
            sheet != null -> sheet
            paper >= 102 && paper - table >= (rimSpread + 4).coerceAtMost(24) ->
                openSheet(gray, w, h, table + (paper - table) / 2)
            else -> null
        }
        bounds = crop?.withMargin(w, h, width, height) ?: Paper(0, 0, width, height)
        warp = sheet?.let { safeCorners(gray, w, h, it, width, height, 4096) }
    }

    private fun openSheet(gray: IntArray, w: Int, h: Int, threshold: Int): Paper? {
        val horizontal = Edges(h, w)
        val vertical = Edges(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            if (gray[y * w + x] <= threshold) continue
            horizontal.include(y, x)
            vertical.include(x, y)
        }
        if (!horizontal.hasMargins() && !vertical.hasMargins()) return null
        return Paper(horizontal.first.min(), vertical.first.min(), horizontal.last.max(), vertical.last.max())
    }

    /** Only the outer spans matter. Holes between them are ink, including solid rules. */
    private class Edges(lines: Int, private val depth: Int) {
        val first = IntArray(lines) { depth }
        val last = IntArray(lines)

        fun include(line: Int, position: Int) {
            first[line] = minOf(first[line], position)
            last[line] = maxOf(last[line], position + 1)
        }

        // Without a closed contour require two opposing margins over most of
        // the frame, so ordinary text on an edge-to-edge page cannot trigger a crop.
        fun hasMargins() = first.indices.count {
            first[it] > 0 && last[it] < depth && last[it] - first[it] >= 16
        } > first.size * .6
    }

    fun enhance(pixels: IntArray, count: Int) {
        for (i in 0 until count) pixels[i] = enhance(pixels[i])
    }

    private fun enhance(color: Int): Int {
        val r = color ushr 16 and 255
        val g = color ushr 8 and 255
        val b = color and 255
        // Use the brightest channel to spare saturated logos and tinted paper.
        val delta = darken[maxOf(r, g, b)]
        return color - minOf(delta, minOf(r, g, b)) * 0x010101
    }

    private fun percentile(bins: IntArray, rank: Int): Int {
        var remaining = rank
        for (i in bins.indices) {
            remaining -= bins[i]
            if (remaining <= 0) return i
        }
        return 255
    }
}
