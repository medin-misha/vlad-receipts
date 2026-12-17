package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper

/** Preview only. A mask that actually refined the contour must be recomputed.
 * Never reuse predicted geometry across frames or pause full-resolution clipping checks. */
internal class SegmentationCadence {
    private var last = -1L
    private var lastBox: Paper? = null
    private var width = 0
    private var height = 0
    private val scene = IntArray(24 * 24)

    fun reset() { last = -1L }

    fun needsModel(gray: IntArray, w: Int, h: Int, seen: Observation, now: Long): Boolean {
        val box = seen.qualityArea(w, h)
        val empty = !seen.visible && !seen.printed && seen.box == null
        if (box == null && !empty || seen.clipped || minOf(w, h) < 70) {
            reset()
            return true
        }
        var fresh = last < 0 || now - last !in 0L until 260L || width != w || height != h || box != lastBox
        // Cheap scene-change probe even for two sheets with identical outlines.
        if (!fresh) {
            var changed = 0
            for (i in scene.indices) {
                val p = ((2 * (i / 24) + 1) * h / 48) * w + (2 * (i % 24) + 1) * w / 48
                if (kotlin.math.abs(gray[p] - scene[i]) > 32 && ++changed >= 4) {
                    fresh = true
                    break
                }
            }
        }
        if (!fresh) return false
        last = now
        lastBox = box
        width = w
        height = h
        for (i in scene.indices) {
            scene[i] = gray[((2 * (i / 24) + 1) * h / 48) * w + (2 * (i % 24) + 1) * w / 48]
        }
        return true
    }
}

/** Only a high-resolution contour with print can promote a model hint to a capture. */
internal class CameraDetector(
    private val segment: (IntArray, Int, Int) -> Paper? = ReceiptSegmentation::find
) {
    private val frame = ReceiptDetector()
    private val local = ReceiptDetector()
    private var patch = IntArray(0)
    val clippedSheet get() = frame.clippedSheet
    var zoomHint: Paper? = null
        private set

    fun section(gray: IntArray, w: Int, h: Int) = frame.section(gray, w, h)

    fun observe(
        gray: IntArray, w: Int, h: Int, cadence: SegmentationCadence? = null, now: Long = 0
    ): Observation {
        zoomHint = null
        val seen = frame.observe(gray, w, h)
        if (cadence != null && !cadence.needsModel(gray, w, h, seen, now)) return seen
        if (seen.clipped) {
            val hint = segment(gray, w, h)?.takeIf { it.isLongRoll(w, h) } ?: return seen
            return frame.recoverRoll(gray, w, h, hint) ?: seen
        }
        val result = refineObservation(gray, w, h, seen)
        if (result !== seen) cadence?.reset()
        return result
    }

    private fun refineObservation(gray: IntArray, w: Int, h: Int, seen: Observation): Observation {
        val box = seen.box
        val hint = segment(gray, w, h) ?: return seen
        val bounded = box?.takeIf { it.width < w && it.height < h }
        if (seen.printed && bounded != null) {
            // Prefer a complete outline. A large pool of light can contain a much
            // smaller ticket but must not be trimmed if there is print outside it.
            if (hint.width * hint.height * 2 > box.width * box.height ||
                hint.left < box.left || hint.top < box.top || hint.right > box.right ||
                hint.bottom > box.bottom || ReceiptCorners.find(gray, w, h, box) != null) return seen
        }
        val refined = refine(gray, w, h, hint)
        if (refined != null && !(seen.printed && box != null &&
                frame.hasOutsideInk(gray, w, box, refined, checkStrokes = true))) {
            return Observation(refined, printed = true, visible = true)
        }

        // Grain, shadows or objects next to the roll can veto cropping. Keep
        // full-frame checks, but don't lose the long receipt's metering areas.
        if (seen.printed && bounded == null && box != null && hint.isLongRoll(w, h) &&
            hint.hasDistributedInk(gray, w)) return seen.copy(focusArea = hint)
        if (refined != null) return seen

        // Faint strokes can guide zoom before AF resolves the rows. A bright
        // rectangle alone must not trigger directed zoom or replace a known sheet.
        if (seen.printed && bounded != null || hint.width * hint.height > gray.size * .18 ||
            !hasFaintInk(gray, w, hint, contrast = 9)) return seen
        // Keep a margin for quantization at the edges of the 80x80 mask.
        val dx = (w + MASK_SIDE - 1) / MASK_SIDE
        val dy = (h + MASK_SIDE - 1) / MASK_SIDE
        zoomHint = Paper((hint.left - dx).coerceAtLeast(0), (hint.top - dy).coerceAtLeast(0),
            (hint.right + dx).coerceAtMost(w), (hint.bottom + dy).coerceAtMost(h))
        return Observation(hint, printed = false, visible = true)
    }

    private fun refine(gray: IntArray, w: Int, h: Int, hint: Paper): Paper? {
        // Re-estimate the background locally. A receipt below 1% of the frame can be
        // well above the minimum area in this window. Never crop to the coarse mask.
        val dx = maxOf(12, hint.width / 4, (82 - hint.width) / 2)
        val dy = maxOf(12, hint.height / 4, (82 - hint.height) / 2)
        val left = maxOf(0, hint.left - dx)
        val top = maxOf(0, hint.top - dy)
        val width = minOf(w, hint.right + dx) - left
        val height = minOf(h, hint.bottom + dy) - top
        if (width == w && height == h || minOf(width, height) < 70) return null
        if (patch.size != width * height) patch = IntArray(width * height)
        for (row in 0 until height) {
            val start = (top + row) * w + left
            gray.copyInto(patch, row * width, start, start + width)
        }
        val found = local.find(patch, width, height) ?: return null
        val box = Paper(left + found.left, top + found.top, left + found.right, top + found.bottom)
        val overlap = maxOf(0, minOf(hint.right, box.right) - maxOf(hint.left, box.left)) *
            maxOf(0, minOf(hint.bottom, box.bottom) - maxOf(hint.top, box.top))
        if (overlap < .60 * maxOf(box.width * box.height, hint.width * hint.height)) return null
        return box.takeIf { ReceiptCorners.find(gray, w, h, it) != null }
    }
}
