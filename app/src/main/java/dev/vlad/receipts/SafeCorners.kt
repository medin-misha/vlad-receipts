package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val TABLE_MARGIN = 15

/** Round towards the table. The margin is in image pixels, not detection samples. */
internal fun Paper.withMargin(w: Int, h: Int, width: Int, height: Int): Paper {
    fun offset(distance: Int, samples: Int, size: Int): Int {
        // The edge may start immediately after the last background sample.
        val outside = ceil((distance - .5) * size / samples).toInt()
        return maxOf(0, outside - TABLE_MARGIN)
    }
    return Paper(offset(left, w, width), offset(top, h, height),
        width - offset(w - right, w, width), height - offset(h - bottom, h, height))
}

internal fun Paper.corners() = floatArrayOf(left.toFloat(), top.toFloat(), right.toFloat(), top.toFloat(),
    right.toFloat(), bottom.toFloat(), left.toFloat(), bottom.toFloat())

internal class ReceiptWarp(val corners: FloatArray, val width: Int, val height: Int)

/** Map the unit square to the source quadrilateral. Coordinates are pixel boundaries. */
internal class Projection(p: FloatArray) {
    val x0 = p[0].toDouble()
    val y0 = p[1].toDouble()
    private val dx1 = p[2].toDouble() - p[4]
    private val dx2 = p[6].toDouble() - p[4]
    private val dx3 = x0 - p[2] + p[4] - p[6]
    private val dy1 = p[3].toDouble() - p[5]
    private val dy2 = p[7].toDouble() - p[5]
    private val dy3 = y0 - p[3] + p[5] - p[7]
    private val det = dx1 * dy2 - dx2 * dy1
    val g = (dx3 * dy2 - dx2 * dy3) / det
    val k = (dx1 * dy3 - dx3 * dy1) / det
    val a = p[2] * (1 + g) - x0
    val b = p[6] * (1 + k) - x0
    val d = p[3] * (1 + g) - y0
    val e = p[7] * (1 + k) - y0
    val valid = det < -1e-6 && minOf(1 + g, 1 + k, 1 + g + k) > .1
}

/** Straight and poorly fitted sheets use the outer bounding box without resampling. */
internal fun safeCorners(
    gray: IntArray, w: Int, h: Int, box: Paper, width: Int, height: Int, maxSide: Int
): ReceiptWarp? {
    val fit = ReceiptCorners.fitSheet(gray, w, h, box) ?: return null
    val p = fit.corners
    if (maxOf(abs(p[0] - p[6]), abs(p[2] - p[4]), abs(p[1] - p[3]), abs(p[7] - p[5])) <= 2f)
        return null

    val projection = Projection(p)
    if (!projection.valid) return null
    val sx = width.toDouble() / w
    val sy = height.toDouble() / h
    fun edge(i: Int, j: Int) = hypot((p[i] - p[j]) * sx, (p[i + 1] - p[j + 1]) * sy)
    val top = edge(0, 2)
    val bottom = edge(6, 4)
    val left = edge(0, 6)
    val right = edge(2, 4)
    if (minOf(top, bottom, left, right) < 16) return null
    val paperW = sqrt(top * bottom)
    val paperH = sqrt(left * right)
    val scale = minOf(maxOf(top, bottom, left, right), maxSide.toDouble()) / maxOf(paperW, paperH)

    // A bend can protrude past a fitted line even halfway along a sloping side.
    // Project the outer pixels of each row back onto the straightened sheet.
    var u0 = 0.0
    var u1 = 1.0
    var v0 = 0.0
    var v1 = 1.0
    fun include(x: Double, y: Double) = with(projection) {
        val ax = a - x * g
        val bx = b - x * k
        val dy = d - y * g
        val ey = e - y * k
        val divisor = ax * ey - bx * dy
        val u = ((x - x0) * ey - (y - y0) * bx) / divisor
        val v = ((y - y0) * ax - (x - x0) * dy) / divisor
        u0 = minOf(u0, u)
        u1 = maxOf(u1, u)
        v0 = minOf(v0, v)
        v1 = maxOf(v1, v)
    }
    for (y in box.top until box.bottom) {
        var first = box.left
        var end = box.right
        while (first < end && gray[y * w + first] <= fit.threshold) first++
        if (first == end) continue
        while (gray[y * w + end - 1] <= fit.threshold) end--
        // Bilinear sampling can mix paper into the adjacent half pixel.
        // On a reduced grid the boundary can be anywhere between sample centres.
        include(first - .5, y - .5)
        include(first - .5, y + 1.5)
        include(end + .5, y - .5)
        include(end + .5, y + 1.5)
    }

    // Expand in the output plane so perspective cannot shrink the far margin.
    val spanW = (u1 - u0) * paperW
    val spanH = (v1 - v0) * paperH
    if (!spanW.isFinite() || !spanH.isFinite()) return null
    val border = 2 * TABLE_MARGIN
    val factor = minOf(scale, (maxSide - border) / maxOf(spanW, spanH))
    val innerW = (spanW * factor).roundToInt()
    val innerH = (spanH * factor).roundToInt()
    if (minOf(innerW, innerH) < 16 || (innerW + border).toLong() * (innerH + border) > width.toLong() * height)
        return null
    val du = TABLE_MARGIN * (u1 - u0) / innerW
    val dv = TABLE_MARGIN * (v1 - v0) / innerH
    val corners = FloatArray(8)
    for (i in corners.indices step 2) {
        val u = if (i == 0 || i == 6) u0 - du else u1 + du
        val v = if (i < 4) v0 - dv else v1 + dv
        with(projection) {
            val divisor = 1 + g * u + k * v
            if (divisor <= .1) return null
            val x = (x0 + a * u + b * v) * sx / divisor
            val y = (y0 + d * u + e * v) * sy / divisor
            // Never stretch the last row or column to simulate missing table.
            if (x !in 0.0..width.toDouble() || y !in 0.0..height.toDouble()) return null
            corners[i] = x.toFloat()
            corners[i + 1] = y.toFloat()
        }
    }
    return ReceiptWarp(corners, innerW + border, innerH + border)
}
