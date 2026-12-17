package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper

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

    fun observe(gray: IntArray, w: Int, h: Int): Observation {
        zoomHint = null
        val seen = frame.observe(gray, w, h)
        val box = seen.box
        if (seen.clipped) return seen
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
