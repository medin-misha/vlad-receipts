package dev.vlad.receipts

import kotlin.math.hypot

/** Pixel boundaries on the detection grid, clockwise from the top left. */
internal fun safeCorners(gray: IntArray, w: Int, h: Int, box: ReceiptDetector.Paper): FloatArray {
    val short = minOf(box.width, box.height)
    fun paddedBox(): FloatArray {
        val pad = maxOf(4, short / 12)
        val left = maxOf(0, box.left - pad).toFloat()
        val top = maxOf(0, box.top - pad).toFloat()
        val right = minOf(w, box.right + pad).toFloat()
        val bottom = minOf(h, box.bottom + pad).toFloat()
        return floatArrayOf(left, top, right, top, right, bottom, left, bottom)
    }

    val points = ReceiptCorners.find(gray, w, h, box) ?: return paddedBox()
    val margin = maxOf(1f, short * .007f)
    val expanded = FloatArray(8)
    for (i in points.indices step 2) {
        val prev = (i + 6) % 8
        val next = (i + 2) % 8
        val ax = points[i] - points[prev]
        val ay = points[i + 1] - points[prev + 1]
        val bx = points[next] - points[i]
        val by = points[next + 1] - points[i + 1]
        val a = hypot(ax, ay)
        val b = hypot(bx, by)
        val cross = ax * by - ay * bx
        if (minOf(a, b) < 16 || cross < .5f * a * b) return paddedBox()
        // Intersect the two edges after moving each outwards by the same distance.
        val dx = margin * (b * ax - a * bx) / cross
        val dy = margin * (b * ay - a * by) / cross
        expanded[i] = (points[i] + dx).coerceIn(0f, w.toFloat())
        expanded[i + 1] = (points[i + 1] + dy).coerceIn(0f, h.toFloat())
    }
    // A fitted line can ignore a bulge that extends past the small margin.
    if (minOf(expanded[0], expanded[6]) > box.left || minOf(expanded[1], expanded[3]) > box.top ||
        maxOf(expanded[2], expanded[4]) < box.right || maxOf(expanded[5], expanded[7]) < box.bottom
    ) return paddedBox()
    return expanded
}
