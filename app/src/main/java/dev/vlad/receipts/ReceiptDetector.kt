package dev.vlad.receipts

import kotlin.math.max
import kotlin.math.min

/** Light paper with visible print, in either sensor orientation. */
class ReceiptDetector(private val allowCurvedGrip: Boolean = false) {
    data class Paper(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        internal val compact get() = max(width, height) <= 1.8 * min(width, height)
    }

    // Measure both axes relative to the frame, independent of sensor rotation.
    private fun Paper.centerDistance(w: Int, h: Int): Double {
        val dx = (left + right - w).toDouble() / w
        val dy = (top + bottom - h).toDouble() / h
        return dx * dx + dy * dy
    }

    private fun Paper.overlapsCenter(w: Int, h: Int) =
        left < w - w / 4 && right > w / 4 && top < h - h / 4 && bottom > h / 4

    private var mask = ByteArray(0)
    private var queue = IntArray(0)
    private val rim = IntArray(256)
    private val center = IntArray(256)
    private val histogram = IntArray(256)
    var paperVisible = false
        private set
    internal var clippedSheet: Paper? = null
        private set

    data class Observation(
        val box: Paper?, val printed: Boolean, val visible: Boolean, val clipped: Boolean = false,
        // A mask can guide AF when print is confirmed but the contour is ambiguous.
        // Never use it to crop the document or to authorize capture.
        val focusArea: Paper? = null
    )

    fun observe(gray: IntArray, w: Int, h: Int): Observation {
        val sheet = find(gray, w, h)
        val outer = sheet ?: clippedSheet ?: merged ?: focusHint
        if (outer != null && outer.overlapsCenter(w, h) &&
            (clippedSheet != null || outer === merged || outer.compact && outer.width * outer.height >= gray.size / 10)) {
            val inner = insideLightPool(gray, w, h, outer)
            if (inner != null) {
                clippedSheet = null
                return Observation(inner, true, true)
            }
        }
        if (sheet != null) return Observation(sheet, true, true)
        if (min(w, h) < 70) return Observation(null, false, false)
        val pool = clippedSheet ?: merged
        if (pool != null) recoverRoll(gray, w, h, pool)?.let { return it }
        if (clippedSheet != null) return Observation(focusHint, false, paperVisible, true)
        // A visible but unfocused sheet can trigger metering only, never the shutter.
        val text = hasTextCandidate(gray, w, h)
        return Observation(if (text) Paper(0, 0, w, h) else focusHint, text, paperVisible)
    }

    /** Only the search window comes from a light pool or a prediction. */
    internal fun recoverRoll(gray: IntArray, w: Int, h: Int, window: Paper): Observation? {
        if (!window.overlapsCenter(w, h)) return null
        val roll = ReceiptCorners.litRoll(gray, w, h, window) ?: return null
        val white = quantile(center, center.sum() * 3 / 4)
        if (!printed(gray, w, roll, white) ||
            hasOutsideInk(gray, w, Paper(0, 0, w, h), roll, checkStrokes = true, paperFloor = white)) return null
        clippedSheet = null
        return Observation(roll, true, true)
    }

    // On a textured table the torch can join a small receipt to a bright
    // region reaching the rim. Use the center of the preview to estimate white
    // independently of the rim, then require print and four real paper edges.
    private fun insideLightPool(gray: IntArray, w: Int, h: Int, outer: Paper): Paper? {
        val white = quantile(center, center.sum() * 95 / 100)
        if (white < 120 || white - quantile(histogram, gray.size / 2) < 36) return null
        if (clippedSheet == null && ReceiptCorners.find(gray, w, h, outer) != null) return null
        val threshold = white - min(white / 8, 22)
        val inner = components(gray, w, h, (gray.size + 99) / 100, threshold, white, 0,
            probe = true, threshold = threshold) ?: return null
        if (!inner.overlapsCenter(w, h) || inner.left < outer.left || inner.top < outer.top ||
            inner.right > outer.right || inner.bottom > outer.bottom) return null
        // The smoothed mask can stop just inside a shaded paper edge. Fit
        // against the original pixels, with room for that transition.
        val box = if (ReceiptCorners.find(gray, w, h, inner) != null) inner else {
            val padded = Paper(inner.left - 2, inner.top - 2, inner.right + 2, inner.bottom + 2)
            if (ReceiptCorners.find(gray, w, h, padded) == null) return null
            padded
        }
        return box.takeUnless { hasOutsideInk(gray, w, outer, it, checkStrokes = true, paperFloor = threshold) }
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
    private var merged: Paper? = null

    fun find(gray: IntArray, w: Int, h: Int): Paper? {
        paperVisible = false
        clippedSheet = null
        focusHint = null
        merged = null
        require(gray.size == w * h)
        if (min(w, h) < 70) return null
        if (gray.size != mask.size) {
            mask = ByteArray(gray.size)
            queue = IntArray(gray.size)
        }
        // Estimate the background from the rim, so a change of exposure need not reset a fixed cutoff.
        rim.fill(0)
        center.fill(0)
        histogram.fill(0)
        var rimCount = 0
        for (y in 0 until h) for (x in 0 until w) {
            val value = gray[y * w + x]
            histogram[value]++
            if (x in w / 4 until w - w / 4 && y in h / 4 until h - h / 4) center[value]++
            if (x < 3 || y < 3 || x >= w - 3 || y >= h - 3) {
                rim[value]++
                rimCount++
            }
        }
        val median = quantile(rim, rimCount / 2)
        val dark = quantile(rim, rimCount / 4)
        val spread = quantile(rim, rimCount * 3 / 4) - dark
        val minContrast = (spread + 3).coerceAtMost(18)
        val minArea = (gray.size + 99) / 100
        // A white wall at the border can be brighter than all of the paper.
        // Prefer the same minimum area near the aim point when it has contrast.
        val centralWhite = quantile(center, center.sum() - minArea + 1)
        val bright = if (centralWhite >= 102 && centralWhite - median >= minContrast)
            centralWhite else quantile(histogram, gray.size - minArea + 1)
        // If the 90th percentile still looks like the table, even a minimum-size
        // slip can set the threshold.
        val usual = min(quantile(histogram, gray.size * 9 / 10), bright)
        val paper = if (usual >= 102 && usual - median >= minContrast) usual else bright
        // A close-up can cover most of the rim, leaving a strip of table on just
        // one side. Otherwise the median describes the paper and the whole-frame
        // fallback can mistakenly accept a column of items with all prices cut off.
        val background = if (paper - median < minContrast && median - dark >= 48) dark else median
        if (paper < 102 || paper - background < minContrast) return null
        val candidate = components(gray, w, h, minArea, background, paper, minContrast)
        val centralCut = clippedSheet?.takeIf { it.overlapsCenter(w, h) } ?: merged
        // A small peripheral ticket must not take over while the main sheet
        // is cut or joined to the table. Otherwise keep off-center shots valid.
        val found = candidate?.takeUnless { centralCut != null && !it.overlapsCenter(w, h) }
        if (found != null) clippedSheet = null
        else if (candidate != null) focusHint = null
        // A pool of light can reach the frame edge even when the ticket is complete.
        // Keep that cut as a veto unless a separate printed sheet is verified inside.
        val cut = centralCut ?: clippedSheet
        if (found == null && cut != null) {
            // Use the lit part of the rim when possible. A threshold near the
            // brightest paper alone can lose the shaded ends of a long roll.
            // A wall as bright as the paper is not a sample of the table.
            var tableCount = 0
            for (i in 0..bright - 12) tableCount += rim[i]
            val glow = quantile(rim, tableCount * 95 / 100)
            val cutoff = if (glow > background + 12) glow + 4
                else bright - max(8, (bright - background) / 10)
            if (cutoff <= background || min(cut.width, cut.height) < 32) return null
            val inner = components(gray, w, h, minArea, background, bright, minContrast,
                probe = true, cutoff = cutoff) ?: return null
            // A narrow reflection may change just one bound. The other three
            // can coincide with the original box, even for a full-height roll.
            if (inner.left < cut.left || inner.top < cut.top ||
                inner.right > cut.right || inner.bottom > cut.bottom ||
                ReceiptCorners.find(gray, w, h, inner, cutoff) == null ||
                hasOutsideInk(gray, w, cut, inner, checkStrokes = true)) return null
            clippedSheet = null
            return inner
        }
        if (found != null && (!found.compact || found.width * found.height < gray.size / 5)) return found
        // Near 10% coverage the 90th percentile can fall anywhere between
        // table and paper as the lens moves. Prefer the broader midtone.
        val midtone = quantile(histogram, gray.size * 3 / 4)
        val litTable = if (midtone > (background + paper) / 2) midtone else paper
        if (litTable <= (background + paper) / 2 || bright - litTable < 16) return found
        val inner = components(gray, w, h, minArea, litTable, bright, minContrast, probe = true)
            ?: return found
        if (!inner.compact || inner.width * inner.height > gray.size / 3) return found
        if (found != null) {
            // Do not substitute a different object or trim a large printed document.
            if (inner.width * inner.height * 2 > found.width * found.height ||
                inner.left <= found.left || inner.top <= found.top ||
                inner.right >= found.right || inner.bottom >= found.bottom ||
                hasOutsideInk(gray, w, found, inner)) return found
        }
        // A patch of glare rarely has four supported edges.
        return if (ReceiptCorners.find(gray, w, h, inner) != null) inner else found
    }

    internal fun hasOutsideInk(
        gray: IntArray, w: Int, outer: Paper, inner: Paper, checkStrokes: Boolean = false,
        paperFloor: Int = 0
    ): Boolean {
        val dx = if (checkStrokes) 2 else max(2, outer.width / 32)
        val dy = if (checkStrokes) 2 else max(2, outer.height / 32)
        // Twelve scattered pixels across a textured tabletop are not a line
        // of ink. Require strokes to cluster locally around the same text.
        val cell = if (checkStrokes) 32 else max(outer.width, outer.height)
        val clusters = IntArray((outer.width + cell - 1) / cell)
        for (y in outer.top + dy until outer.bottom - dy) {
            if ((y - outer.top) % cell == 0) clusters.fill(0)
            for (x in outer.left + dx until outer.right - dx) {
                if (y in inner.top - 1..inner.bottom + 1 && x in inner.left - 1..inner.right + 1) continue
                val i = y * w + x
                // Compare adjacent 2x2 blocks. Individual noisy pixels on a large
                // tabletop otherwise look like dozens of extra printed strokes.
                val pixel = gray[i] + gray[i + 1] + gray[i + w] + gray[i + w + 1]
                val left = gray[i - 2] + gray[i - 1] + gray[i + w - 2] + gray[i + w - 1]
                val up = gray[i - 2 * w] + gray[i - 2 * w + 1] + gray[i - w] + gray[i - w + 1]
                if (max(left, up) - pixel < 4 * 24) continue
                // A light pool has a single step down to the table. A dark
                // printed stroke also has a lighter surface on its far side.
                if (checkStrokes) {
                    // Weak marks in dark wood grain lack bright paper on both sides.
                    val light = min(4 * paperFloor, pixel + 4 * 64).coerceAtLeast(pixel + 4 * 24)
                    fun lighterAfter(step: Int, room: Int): Boolean {
                        for (n in 2..min(12, room - 2)) {
                            val j = i + n * step
                            if (gray[j] + gray[j + 1] + gray[j + w] + gray[j + w + 1] >= light)
                                return true
                        }
                        return false
                    }
                    if (!(left >= light && lighterAfter(1, outer.right - x)) &&
                        !(up >= light && lighterAfter(w, outer.bottom - y))) continue
                }
                if (++clusters[(x - outer.left) / cell] >= 12) return true
            }
        }
        return false
    }

    private fun components(
        gray: IntArray, w: Int, h: Int, minArea: Int, background: Int, paper: Int, minContrast: Int,
        probe: Boolean = false, cutoff: Int? = null,
        threshold: Int = cutoff ?: ((background + paper) / 2 + (paper - background - 80).coerceAtLeast(0) / 5)
    ): Paper? {
        // Keep the torch halo on a dark textured mat out of the paper component.
        for (i in gray.indices) mask[i] = if (gray[i] > threshold) 1 else 0
        if (cutoff != null) {
            // Break thin bright connections even when they are as white as
            // the sheet. Leave the rim intact so real edge contact survives.
            val r = max(2, min(w, h) / 120)
            for (y in r until h - r) for (x in r until w - r) {
                val i = y * w + x
                if (mask[i].toInt() != 0 &&
                    (gray[i - r] <= threshold && gray[i + r] <= threshold ||
                     gray[i - r * w] <= threshold && gray[i + r * w] <= threshold)) mask[i] = 0
            }
        } else if (probe) {
            // Suppress bright speckles before bridging gaps. Keep the actual rim
            // and all source pixels intact for clipping, print and corner checks.
            for (y in 1 until h - 1) {
                val row = y * w
                var left = gray[row - w] + gray[row] + gray[row + w]
                var center = gray[row - w + 1] + gray[row + 1] + gray[row + w + 1]
                for (i in row + 1 until row + w - 1) {
                    val right = gray[i - w + 1] + gray[i + 1] + gray[i + w + 1]
                    mask[i] = if (left + center + right > threshold * 9) 1 else 0
                    left = center
                    center = right
                }
            }
        }
        // A thin printed rule can divide the sheet. Connect short interior gaps only
        // in the component mask; edge fitting and text detection still see the original.
        val gap = max(2, max(w, h) / 115)
        for (x in 0 until w step 6) bridgeGaps(x, w, h, gap)
        for (y in 0 until h step 6) bridgeGaps(y * w, 1, w, gap)

        // Flood-fill the entire frame. Scan order changes with sensor rotation.
        var best: Paper? = null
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
            if (size < minArea) continue
            val box = Paper(left, top, right, bottom)
            val long = max(box.width, box.height)
            val short = min(box.width, box.height)
            // A square ticket can have more paper than a longer, narrow roll.
            // Keep the area floor, but do not penalize it for its short length.
            val compact = box.compact
            val minLength = when {
                compact -> .12
                size >= gray.size / 12 -> .25
                else -> .15
            }
            if (long < max(w, h) * minLength || short < 16) continue
            val touchesEdge = left < 2 || top < 2 || right > w - 2 || bottom > h - 2
            if (touchesEdge && probe) continue
            // A strip beyond the tabletop is not evidence of clipping. Keep
            // genuine printed slips even when they are far from the aim point.
            if (touchesEdge && !box.overlapsCenter(w, h) && !printed(gray, w, box, paper)) continue
            // Cropped or blurred paper must not unlock another shot of the same receipt.
            if (!probe) paperVisible = true
            // Test for fingers before the density and clipping vetoes. A hand
            // can make a narrow roll span the entire width of the preview.
            if (!probe && short >= 32 && size < box.width * box.height * .9) {
                val inner = ReceiptCorners.withoutProtrusions(gray, w, box, threshold)
                if (inner != null && inner.width * inner.height >= minArea &&
                    inner.centerDistance(w, h) < (best?.centerDistance(w, h) ?: Double.MAX_VALUE) &&
                    ReceiptCorners.find(gray, w, h, inner) != null && printed(gray, w, inner, paper) &&
                    !hasOutsideInk(gray, w, box, inner, checkStrokes = true, paperFloor = threshold)) {
                    best = inner
                    continue
                }
                // Only final cropping can accept this weaker hypothesis. The cropper
                // verifies all four curved edges and checks the discarded area for ink.
                if (allowCurvedGrip && touchesEdge) {
                    val held = ReceiptCorners.withoutProtrusions(gray, w, box, threshold, curved = true)
                    if (held != null && held.width * held.height >= minArea &&
                        held.centerDistance(w, h) < (best?.centerDistance(w, h) ?: Double.MAX_VALUE) &&
                        printed(gray, w, held, paper)) {
                        best = held
                        continue
                    }
                }
            }
            if (size < box.width * box.height * .58) {
                // A narrow roll joined to a band of lit table can be too
                // sparse for a sheet. Retry without declaring it clipped.
                if (touchesEdge && w / 2 in left until right && h / 2 in top until bottom)
                    merged = box
                continue
            }
            val distance = box.centerDistance(w, h)
            if (touchesEdge) {
                // A definite cut through the paper differs from an invisible contour.
                if (paper - background >= 2 * minContrast &&
                    distance < (clippedSheet?.centerDistance(w, h) ?: Double.MAX_VALUE)) clippedSheet = box
                continue
            }
            if (!probe && distance < (focusHint?.centerDistance(w, h) ?: Double.MAX_VALUE)) focusHint = box
            if (distance < (best?.centerDistance(w, h) ?: Double.MAX_VALUE) &&
                printed(gray, w, box, paper)) best = box
        }
        return best
    }

    private fun printed(gray: IntArray, w: Int, box: Paper, paper: Int): Boolean {
        val vertical = box.height >= box.width
        return hasPrint(gray, w, box, paper, vertical, box.compact) ||
            box.compact && hasPrint(gray, w, box, paper, !vertical, true)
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

    // On a pale tabletop there may be no closed contour. Look for print across
    // the frame and let ML Kit confirm the receipt before saving.
    private fun hasTextCandidate(gray: IntArray, w: Int, h: Int): Boolean {
        if (min(w, h) < 70) return false
        val paper = quantile(histogram, gray.size * 95 / 100)
        if (paper < 102) return false
        val frame = Paper(0, 0, w, h)
        return hasPrint(gray, w, frame, paper, true) || hasPrint(gray, w, frame, paper, false)
    }

    private fun hasPrint(gray: IntArray, stride: Int, box: Paper, paper: Int,
                         vertical: Boolean, compact: Boolean = false): Boolean {
        val across = if (vertical) 1 else stride
        val along = if (vertical) stride else 1
        val start = box.top * stride + box.left
        val length = if (vertical) box.height else box.width
        val width = if (vertical) box.width else box.height
        val required = max(if (width < 70) 2 else 3, width / 50)
        val localRequired = max(3, width / 70)
        // One text line is enough. Look for strokes with some thickness and
        // at least one end across the other axis. Blurred parallel bands can
        // otherwise look like sharp print when scanned sideways.
        for (line in length / 16 until length * 15 / 16 - 1) {
            val row = start + line * along
            var strokes = 0
            var localEdges = 0
            var hasEnd = false
            for (p in width / 12 until width * 11 / 12) {
                val i = row + p * across
                val edge = gray[i - across] - gray[i]
                if (edge < 22) continue
                val next = i + along
                val nextEdge = gray[next - across] - gray[next]
                if (nextEdge < 22) continue
                val dark = gray[i] < paper - 32 && gray[next] < paper - 32
                val local = compact && edge >= 24 && nextEdge >= 24
                if (!dark && !local) continue
                if (dark) strokes++
                if (local) localEdges++
                if (gray[i - along] - gray[i] >= 22 || gray[next + along] - gray[next] >= 22)
                    hasEnd = true
                if (hasEnd && (strokes >= required || localEdges >= localRequired)) return true
            }
        }
        return false
    }
}
