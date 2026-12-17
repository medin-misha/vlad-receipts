package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

/** Search the middle half of each axis at the original resolution. A slip too
 * small for full-frame detection may suggest a zoom, never a shutter release. */
internal class SmallReceiptProbe {
    private val detector = ReceiptDetector()
    private var center = IntArray(0)

    fun find(gray: IntArray, w: Int, h: Int, hint: Paper? = null): Paper? {
        if (hint != null) return hint.takeIf { hasFaintInk(gray, w, it) }
        val width = w / 2
        val height = h / 2
        val x = w / 4
        val y = h / 4
        if (center.size != width * height) center = IntArray(width * height)
        for (row in 0 until height) {
            val start = (y + row) * w + x
            gray.copyInto(center, row * width, start, start + width)
        }
        val seen = detector.observe(center, width, height)
        val box = seen.box ?: return null
        if (seen.clipped || box.width == width || box.height == height ||
            !seen.printed && !hasFaintInk(center, width, box)) return null
        return Paper(box.left + x, box.top + y, box.right + x, box.bottom + y)
    }

    // Defocus can erase the sharp strokes required by the shutter. Look for
    // darker marks with lighter paper on both sides, away from the border.
    private fun hasFaintInk(gray: IntArray, w: Int, box: Paper): Boolean {
        val dx = maxOf(3, box.width / 8)
        val dy = maxOf(3, box.height / 8)
        var horizontal = 0
        var vertical = 0
        for (y in box.top + dy until box.bottom - dy) {
            for (x in box.left + dx until box.right - dx) {
                val i = y * w + x
                val light = gray[i] + 16
                if (gray[i - 3] >= light && gray[i + 3] >= light) horizontal++
                if (gray[i - 3 * w] >= light && gray[i + 3 * w] >= light) vertical++
                if (minOf(horizontal, vertical) >= 16) return true
            }
        }
        return false
    }
}

/** Kept on the analyzer thread across crop changes. A failed search should
 * not keep zooming in and out on the same table. */
internal class ZoomSearch {
    var active = false
        private set
    private var retryAfter = 0L
    private var tried: IntArray? = null

    fun start(gray: IntArray, w: Int, h: Int, now: Long): Boolean {
        if (now < retryAfter) return false
        // Compare coarse brightness samples in the middle half, where a new
        // slip will appear. Do not retain a camera buffer or react to pixel noise.
        val scene = IntArray(16 * 16) { i ->
            val x = w / 4 + (2 * (i % 16) + 1) * w / 64
            val y = h / 4 + (2 * (i / 16) + 1) * h / 64
            val p = y * w + x
            (gray[p] + gray[p + 1] + gray[p + w] + gray[p + w + 1]) / 4
        }
        val old = tried
        if (old != null && scene.indices.count { abs(scene[it] - old[it]) > 28 } < 6) return false
        tried = scene
        active = true
        return true
    }

    fun finish(now: Long) {
        active = false
        retryAfter = now + 4_000
    }
}

/** One decision per analysis run. CameraX crops about the optical center, so
 * the farthest paper edge, not just the size of the slip, limits magnification. */
internal class AutoZoom(
    private val ratio: Float,
    private val maxRatio: Float,
    private val search: ZoomSearch = ZoomSearch()
) {
    private var anchor: Paper? = null
    private var since = -1L
    private var last = -1L
    val framing get() = anchor != null
    val searching get() = ratio > 1f && search.active

    // Text spanning a blind crop could be just the middle of a large receipt.
    // Keep search AF running, but wait for an outline before allowing a shot.
    fun forCapture(seen: Observation): Observation =
        if (searching && seen.printed) seen.copy(printed = false, box = null) else seen

    fun update(seen: Observation, gray: IntArray, w: Int, h: Int, now: Long, probe: () -> Paper?): Float? {
        if (now - last !in 1..400) {
            since = -1L
            anchor = null
        }
        last = now
        if (ratio > 1f) {
            if (search.active) {
                val box = seen.box
                if (seen.printed && !seen.clipped && box != null && box.width < w && box.height < h) {
                    search.finish(now)
                    since = -1L
                    return null
                }
                if (since < 0) since = now
                if (now - since < 1_000) return null
                val next = minOf(2f, maxRatio)
                if (!seen.clipped && !seen.printed && next >= ratio + .2f) return next
                search.finish(now)
                return 1f
            }
            // Keep the framing through focus sweeps, capture and duplicate checks.
            if (seen.clipped || (!seen.visible && !seen.printed && probe() == null)) {
                if (since < 0) since = now
                if (now - since >= 700) return 1f
            } else since = -1L
            return null
        }

        val box = when {
            seen.clipped -> null
            seen.printed -> seen.box
            seen.box != null && targetRatio(seen.box, w, h) != null -> probe()
            !seen.visible && seen.box == null -> probe()
            else -> null
        }
        val target = box?.let { targetRatio(it, w, h) }
        if (box == null || target == null) {
            if (anchor != null) since = -1L
            anchor = null
            // A false edge warning, for example a torch reflection on wood,
            // can hide the entire receipt. One trial can reveal its outline.
            if (seen.printed || box != null || maxRatio < 1.2f) {
                since = -1L
                return null
            }
            if (since < 0) since = now
            if (now - since >= 1_200) {
                since = now
                if (search.start(gray, w, h, now)) return minOf(1.5f, maxRatio)
            }
            return null
        }
        val old = anchor
        if (old == null || abs(old.left - box.left) > w / 22 || abs(old.right - box.right) > w / 22 ||
            abs(old.top - box.top) > h / 22 || abs(old.bottom - box.bottom) > h / 22) {
            anchor = box
            since = now
            return null
        }
        return target.takeIf { now - since >= 180 }
    }

    private fun targetRatio(box: Paper, w: Int, h: Int): Float? {
        val width = box.width.toFloat() / w
        val height = box.height.toFloat() / h
        val span = maxOf(width, height)
        if (width * height > .18f) return null
        val extent = maxOf(
            width + abs(box.left + box.right - w).toFloat() / w,
            height + abs(box.top + box.bottom - h).toFloat() / h
        )
        // A short slip can span half the width of a tall phone. Let the safe
        // crop decide whether there is room for a useful increase.
        return minOf(maxRatio, 2.5f, .72f / span, .80f / extent).takeIf { it >= 1.2f }
    }
}
