package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper

/** The selected JPEG's own detail sample, never the live preview or a donor exposure. */
internal data class CaptureOutline(val w: Int, val h: Int, val paper: Paper?, val mask: Paper?)

internal fun Paper.scaleOut(w: Int, h: Int, width: Int, height: Int) = Paper(
    left * width / w, top * height / h,
    (right * width + w - 1) / w, (bottom * height + h - 1) / h
)

/** ML Kit sees an upright, possibly reduced bitmap. Undo the rotation before scaling. */
internal fun Paper.unrotate(w: Int, h: Int, angle: Int, width: Int, height: Int): Paper = when (angle) {
    90 -> Paper(top, w - right, bottom, w - left).scaleOut(h, w, width, height)
    180 -> Paper(w - right, h - bottom, w - left, h - top).scaleOut(w, h, width, height)
    270 -> Paper(h - bottom, left, h - top, right).scaleOut(h, w, width, height)
    else -> scaleOut(w, h, width, height)
}

/**
 * Only used after full-frame OCR has confirmed a receipt. A textured table can
 * look like extra ink to the fast path. Require the paper and actual lines to
 * agree, and leave room for the coarse segmentation grid and hidden corners.
 */
internal fun CaptureOutline.confirmedCrop(
    width: Int, height: Int, text: Paper?
): ReceiptCrop? {
    if (text == null) return null
    // Never let an undersized mask cut off a detected curl or a blank end.
    val sheet = if (paper != null && mask != null) {
        Paper(minOf(paper.left, mask.left), minOf(paper.top, mask.top),
            maxOf(paper.right, mask.right), maxOf(paper.bottom, mask.bottom))
    } else mask ?: paper ?: return null
    if (sheet.left <= 0 || sheet.top <= 0 || sheet.right >= w || sheet.bottom >= h) return null
    val margin = maxOf(4, (minOf(sheet.width, sheet.height) + 19) / 20)
    val dx = if (mask == null) margin else maxOf(margin, (2 * w + MASK_SIDE - 1) / MASK_SIDE)
    val dy = if (mask == null) margin else maxOf(margin, (2 * h + MASK_SIDE - 1) / MASK_SIDE)
    val box = Paper(maxOf(0, sheet.left - dx), maxOf(0, sheet.top - dy),
        minOf(w, sheet.right + dx), minOf(h, sheet.bottom + dy)).scaleOut(w, h, width, height)
    // A few lines on a much larger page or stray text outside the proposed
    // crop are not sufficient evidence to discard the rest of the frame.
    if (text.width < box.width / 4 || text.height < box.height / 4 ||
        text.left < box.left + 2 || text.top < box.top + 2 ||
        text.right > box.right - 2 || text.bottom > box.bottom - 2 ||
        box.width == width && box.height == height) return null
    return ReceiptCrop(box)
}
