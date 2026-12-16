package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

/** One luminance sample per four pixels, retained until the next receipt. */
class PreviewSample(gray: IntArray, private val width: Int, private val paper: Paper? = null) {
    // Stagger the sampling across rows. Sampling the same columns every time can
    // miss narrow vertical strokes completely on previews whose width divides by 4.
    private fun position(i: Int) = i * 4 + ((i * 4 / width) and 3)
    private val values = ByteArray(gray.size / 4) { gray[position(it)].toByte() }
    private val changeLimit = values.size / 400

    private fun level(i: Int) = values[i].toInt() and 255

    fun unchanged(gray: IntArray, w: Int, box: Paper? = null): Boolean {
        if (w != width || gray.size / 4 != values.size) return false
        if (box != null) {
            // A whole sheet can move while its repeating print still lines up. Ignore a
            // single wavering boundary and transitions to the full-frame OCR fallback.
            val old = paper
            val h = gray.size / w
            if (old != null && old.width < w && box.width < w && old.height < h && box.height < h &&
                ((abs(old.left - box.left) > 3 && abs(old.right - box.right) > 3) ||
                    (abs(old.top - box.top) > 3 && abs(old.bottom - box.bottom) > 3))) return false
            return !changedPrint(gray, w, box)
        }
        var different = 0
        for (i in values.indices) {
            if (abs(gray[position(i)] - level(i)) <= 32) continue
            if (++different > changeLimit) return false
        }
        return true
    }

    /** Compare local stroke contrast, so a change of exposure need not start a new shot. */
    internal fun changedPrint(gray: IntArray, w: Int, box: Paper): Boolean {
        if (w != width || gray.size / 4 != values.size) return false
        val dx = maxOf(5, box.width / 12)
        val dy = maxOf(5, box.height / 12)
        // A single changed row can be much smaller than the surrounding table.
        val minimum = maxOf(8, box.width * box.height / 6_400)
        var added = 0
        var removed = 0
        var retained = 0
        for (y in box.top + dy until box.bottom - dy) {
            val row = y * w
            val start = (row + box.left + dx + 3) / 4
            val end = (row + box.right - dx) / 4
            for (i in start until end) {
                val p = 4 * i + (y and 3)
                // Neighbours are four sensor pixels away, even on odd-width crops.
                val before = maxOf(level(i + 1), level(i + w), maxOf(level(i - 1), level(i - w))) - level(i)
                val after = maxOf(gray[p + 4], gray[p + 4 * w], maxOf(gray[p - 4], gray[p - 4 * w])) - gray[p]
                when {
                    before > 32 && after > 32 -> retained++
                    before <= 12 && after > 32 -> added++
                    before > 32 && after <= 12 -> removed++
                }
                if (added >= minimum && removed >= minimum) return true
            }
        }
        // An added or missing line is sufficient if other ink is still clearly visible.
        // Uniform disappearance of the print during refocus is not a replacement.
        val changed = maxOf(added, removed)
        return changed >= minimum && retained >= changed
    }
}
