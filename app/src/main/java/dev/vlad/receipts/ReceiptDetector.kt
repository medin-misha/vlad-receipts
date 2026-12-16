package dev.vlad.receipts

import kotlin.math.max
import kotlin.math.min

/** A light paper region with multiple rows of dark strokes, in either sensor orientation. */
class ReceiptDetector {
    data class Paper(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    private var mask = ByteArray(0)
    private var queue = IntArray(0)
    private val rim = IntArray(256)
    private val histogram = IntArray(256)
    var paperVisible = false
        private set
    private var clippedSheet = false

    data class Observation(val box: Paper?, val printed: Boolean, val visible: Boolean, val clipped: Boolean = false)

    // The optional contour detector lives in Android. The JVM preview uses find() directly.
    fun observe(gray: IntArray, w: Int, h: Int,
                contour: ((IntArray, Int, Int) -> Paper?)? = null): Observation {
        val sheet = find(gray, w, h)
        if (sheet != null) return Observation(sheet, true, true)
        if (min(w, h) < 70) return Observation(null, false, false)
        if (clippedSheet) return Observation(focusHint, false, paperVisible, true)
        val alternate = contour?.invoke(gray, w, h)
        val light = quantile(histogram, gray.size * 95 / 100)
        if (alternate != null && hasPrint(gray, w, alternate, light)) {
            return Observation(alternate, true, true)
        }
        // A visible but unfocused sheet can trigger metering only, never the shutter.
        val text = hasTextCandidate(gray, w, h)
        return Observation(if (text) Paper(0, 0, w, h) else alternate ?: focusHint,
            text, paperVisible || alternate != null)
    }

    /** The top and bottom may leave the frame when advancing a long receipt. */
    fun section(gray: IntArray, w: Int, h: Int): Observation {
        if (min(w, h) < 70) return Observation(null, false, false)
        histogram.fill(0)
        for (pixel in gray) histogram[pixel]++
        val printed = hasTextCandidate(gray, w, h)
        return Observation(if (printed) Paper(0, 0, w, h) else null, printed, printed)
    }

    private var focusHint: Paper? = null

    fun find(gray: IntArray, w: Int, h: Int): Paper? {
        paperVisible = false
        clippedSheet = false
        focusHint = null
        require(gray.size == w * h)
        if (min(w, h) < 70) return null
        if (gray.size != mask.size) {
            mask = ByteArray(gray.size)
            queue = IntArray(gray.size)
        }
        // Estimate the background from the rim, so a change of exposure need not reset a fixed cutoff.
        rim.fill(0)
        histogram.fill(0)
        var rimCount = 0
        for (y in 0 until h) for (x in 0 until w) {
            val value = gray[y * w + x]
            histogram[value]++
            if (x < 3 || y < 3 || x >= w - 3 || y >= h - 3) {
                rim[value]++
                rimCount++
            }
        }
        val median = quantile(rim, rimCount / 2)
        val dark = quantile(rim, rimCount / 4)
        // A narrow roll can cover less than a tenth of the frame. Use the bright
        // tail in that case, and compare the contrast with variation on the rim.
        val spread = quantile(rim, rimCount * 3 / 4) - dark
        val minContrast = (spread + 3).coerceAtMost(18)
        val usual = quantile(histogram, gray.size * 9 / 10)
        val paper = if (usual - median >= minContrast) usual else quantile(histogram, gray.size * 98 / 100)
        // A close-up can cover most of the rim, leaving a strip of table on just
        // one side. Otherwise the median describes the paper and the whole-frame
        // fallback can mistakenly accept a column of items with all prices cut off.
        val background = if (paper - median < minContrast && median - dark >= 48) dark else median
        if (paper < 102 || paper - background < minContrast) return null
        // Keep the torch halo on a dark textured mat out of the paper component.
        val threshold = (background + paper) / 2 + (paper - background - 80).coerceAtLeast(0) / 5
        for (i in gray.indices) mask[i] = if (gray[i] > threshold) 1 else 0
        // A thin printed rule can divide the sheet. Connect short interior gaps only
        // in the component mask; edge fitting and text detection still see the original.
        val gap = max(2, max(w, h) / 115)
        for (x in 0 until w step 6) bridgeGaps(x, w, h, gap)
        for (y in 0 until h step 6) bridgeGaps(y * w, 1, w, gap)

        // Flood-fill bright components. A clipped sheet must not trigger the shutter.
        for (start in mask.indices) {
            if (mask[start].toInt() == 0) continue
            var head = 0
            var size = 1
            queue[0] = start
            mask[start] = 0
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            while (head < size) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                left = min(left, x)
                right = max(right, x + 1)
                top = min(top, y)
                bottom = max(bottom, y + 1)
                if (x > 0) size = visit(i - 1, size)
                if (x < w - 1) size = visit(i + 1, size)
                if (y > 0) size = visit(i - w, size)
                if (y < h - 1) size = visit(i + w, size)
            }
            if (size < gray.size / 50) continue
            val box = Paper(left, top, right, bottom)
            val long = max(box.width, box.height)
            val short = min(box.width, box.height)
            // A short receipt under a fixed stand may occupy much less than half
            // of a tall viewfinder. Still require real area and repeated print.
            val minLength = if (size >= gray.size / 12) .35 else .60
            if (long < max(w, h) * minLength || short < 16) continue
            // Cropped or blurred paper must not unlock another shot of the same receipt.
            paperVisible = true
            if (size < box.width * box.height * .58) continue
            if (left < 2 || top < 2 || right > w - 2 || bottom > h - 2) {
                // A definite cut through the paper differs from an invisible contour.
                if (paper - background >= 2 * minContrast) clippedSheet = true
                continue
            }
            focusHint = box
            if (hasPrint(gray, w, box, paper)) return box
        }
        return null
    }

    private fun bridgeGaps(start: Int, step: Int, length: Int, limit: Int) {
        var previous = -limit - 2
        for (i in 0 until length) {
            if (mask[start + i * step].toInt() == 0) continue
            if (i - previous in 2..limit + 1) {
                for (j in previous + 1 until i) mask[start + j * step] = 1
            }
            previous = i
        }
    }

    private fun visit(index: Int, next: Int): Int {
        if (mask[index].toInt() == 0) return next
        mask[index] = 0
        queue[next] = index
        return next + 1
    }

    private fun quantile(bins: IntArray, target: Int): Int {
        var count = 0
        for (i in bins.indices) {
            count += bins[i]
            if (count >= target) return i
        }
        return 255
    }

    // On a pale tabletop there may be no closed contour. Only trigger a photo
    // for repeated lines of ink. ML Kit must confirm the receipt before saving.
    private fun hasTextCandidate(gray: IntArray, w: Int, h: Int): Boolean {
        if (min(w, h) < 70) return false
        val paper = quantile(histogram, gray.size * 95 / 100)
        if (paper < 102) return false
        val frame = Paper(0, 0, w, h)
        return hasPrint(gray, w, frame, paper, true) || hasPrint(gray, w, frame, paper, false)
    }

    private fun hasPrint(gray: IntArray, stride: Int, box: Paper, paper: Int,
                         vertical: Boolean = box.height >= box.width): Boolean {
        val across = if (vertical) 1 else stride
        val along = if (vertical) stride else 1
        val start = box.top * stride + box.left
        val length = if (vertical) box.height else box.width
        val width = if (vertical) box.width else box.height
        // On a tilted receipt one horizontal scan can cross several text lines.
        // Count runs within narrow columns too, where the gaps are still visible.
        val bands = IntArray(4)
        val lines = IntArray(4)
        val inLine = BooleanArray(4)
        val strokes = IntArray(4)
        for (line in length / 16 until length * 15 / 16) {
            val row = start + line * along
            strokes.fill(0)
            for (p in width / 12 until width * 11 / 12) {
                val i = row + p * across
                if (gray[i] < paper - 32 && gray[i - across] - gray[i] >= 22) {
                    strokes[0]++
                    strokes[1 + 3 * p / width]++
                }
            }
            for (part in strokes.indices) {
                val printed = strokes[part] >= max(if (width < 70) 2 else 3, width / if (part == 0) 50 else 120)
                if (printed) {
                    bands[part] = bands[part] or (1 shl (line * 6 / length))
                    if (!inLine[part]) lines[part]++
                }
                inLine[part] = printed
            }
        }
        return lines[0] >= 4 && bands[0].countOneBits() >= 3 ||
            (1..3).count { lines[it] >= 4 && bands[it].countOneBits() >= 3 } >= 2
    }
}
