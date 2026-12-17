package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Rotate about the source origin, then take [bounds] in the rotated plane. */
internal data class ReceiptCrop(
    val bounds: Paper, val angle: Double = 0.0, val sourceBounds: Paper = bounds
)

/** A curved edge need not fit a line, but it should be visible over most of its length. */
private fun continuous(samples: IntArray, depth: Int, reverse: Boolean): Boolean {
    var supported = 0
    var near = 0
    for (i in 1 until samples.size) {
        val d = samples[i]
        if (d < 0 || samples[i - 1] < 0 || abs(d - samples[i - 1]) > 2) continue
        val inset = if (reverse) depth - d else d
        if (inset <= depth / 4) supported++
        if (inset <= maxOf(3, depth / 20)) near++
    }
    return supported >= samples.size * .50 && near >= samples.size * .08
}

/** Use the printed component, never the text box or the coarse neural mask alone. */
internal fun receiptCrop(
    gray: IntArray, w: Int, h: Int, width: Int = w, height: Int = h, verified: Paper? = null
): ReceiptCrop? {
    val detector = ReceiptDetector(allowCurvedGrip = true)
    val sheet = verified ?: detector.observe(gray, w, h).let { seen ->
        seen.box?.takeIf { seen.printed && !seen.clipped }
    } ?: return null
    val edges = ReceiptCorners.sampleEdges(gray, w, h, sheet, 0) ?: return null
    if (edges.contrast < 14) return null
    val tips = ReceiptCorners.find(edges, w, h, sheet)
    if (tips == null && !(continuous(edges.left, sheet.width, false) &&
            continuous(edges.right, sheet.width, true) && continuous(edges.top, sheet.height, false) &&
            continuous(edges.bottom, sheet.height, true))) return null

    // A mostly straight side with one curl can be mistaken for a protruding hand.
    // Follow short bright continuations beyond the fitted box, ignoring runs to the rim.
    val short = minOf(sheet.width, sheet.height)
    val margin = maxOf(4, ceil(short * .025).toInt())
    fun extension(start: Int, along: Int, across: Int, count: Int, room: Int): Int {
        val limit = minOf(room, short / 6 + 1)
        var extra = 0
        for (i in 0 until count) {
            val p = start + i * along
            if (gray[p] <= edges.threshold) continue
            var d = 0
            while (d < limit && gray[p + (d + 1) * across] > edges.threshold) d++
            // Without a line fit the hidden part of a curve needs more slack.
            if (d < limit) extra = maxOf(extra, d)
            else if (tips == null) extra = maxOf(extra, minOf(room, margin))
        }
        return extra
    }
    val start = sheet.top * w + sheet.left
    val end = (sheet.bottom - 1) * w + sheet.right - 1
    val outer = Paper(
        sheet.left - extension(start, w, -1, sheet.height, sheet.left),
        sheet.top - extension(start, 1, -w, sheet.width, sheet.top),
        sheet.right + extension(end, -w, 1, sheet.height, w - sheet.right),
        sheet.bottom + extension(end, -1, w, sheet.width, h - sheet.bottom)
    )
    val padded = Paper(maxOf(0, outer.left - margin), maxOf(0, outer.top - margin),
        minOf(w, outer.right + margin), minOf(h, outer.bottom + margin))
    // Check what we would discard. A narrow shadow between a fingertip and
    // the paper can resemble a line of print inside the retained border.
    if (detector.hasOutsideInk(gray, w, Paper(0, 0, w, h), padded,
            checkStrokes = true, paperFloor = edges.threshold)) return null

    val sx = width.toDouble() / w
    val sy = height.toDouble() / h
    val box = Paper(floor(padded.left * sx).toInt(), floor(padded.top * sy).toInt(),
        ceil(padded.right * sx).toInt().coerceAtMost(width),
        ceil(padded.bottom * sy).toInt().coerceAtMost(height))
    val plain = ReceiptCrop(box).takeUnless { box.width == width && box.height == height }
    if (tips == null) return plain

    // Estimate tilt from both long sides. Keep the original pixels for small gains.
    val angle = if (sheet.height >= sheet.width)
        atan2((tips[6] - tips[0] + tips[4] - tips[2]) * sx, (tips[7] - tips[1] + tips[5] - tips[3]) * sy)
    else atan2((tips[1] - tips[3] + tips[7] - tips[5]) * sy, (tips[2] - tips[0] + tips[4] - tips[6]) * sx)
    if (abs(angle) < .02) return plain
    val c = cos(angle)
    val s = sin(angle)
    var left = Double.POSITIVE_INFINITY
    var top = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    fun include(x: Double, y: Double) {
        val u = c * x * sx - s * y * sy
        val v = s * x * sx + c * y * sy
        left = minOf(left, u)
        right = maxOf(right, u)
        top = minOf(top, v)
        bottom = maxOf(bottom, v)
    }
    // Include inferred hidden tips AND visible bulges between them.
    for (i in tips.indices step 2) include(tips[i].toDouble(), tips[i + 1].toDouble())
    for (y in outer.top until outer.bottom) {
        var a = outer.left
        var b = outer.right
        while (a < b && gray[y * w + a] <= edges.threshold) a++
        if (a == b) continue
        while (gray[y * w + b - 1] <= edges.threshold) b--
        include(a.toDouble(), y + .5)
        include(b.toDouble(), y + .5)
    }
    val pad = (margin + 1) * maxOf(sx, sy)
    val tilted = Paper(floor(left - pad).toInt(), floor(top - pad).toInt(),
        ceil(right + pad).toInt(), ceil(bottom + pad).toInt())
    if (tilted.width * tilted.height >= box.width * box.height * .92) return plain
    // Do not invent pixels where the rotated margin would cross the frame.
    for (x in listOf(tilted.left, tilted.right)) for (y in listOf(tilted.top, tilted.bottom)) {
        if (c * x + s * y !in 0.0..width.toDouble() || c * y - s * x !in 0.0..height.toDouble()) return plain
    }
    return ReceiptCrop(tilted, angle, box)
}
