package dev.vlad.receipts

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Shared by Android and the desktop preview. Coordinates refer to pixel boundaries. */
object ReceiptRectifier {
    const val MAX_SIDE = 2560

    data class Result(
        val pixels: IntArray, val width: Int, val height: Int,
        val corners: FloatArray, val quality: Quality, val padded: Boolean = false
    )

    fun correct(pixels: IntArray, width: Int, height: Int): Result? {
        require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && pixels.size == width * height)
        val sample = luminance(pixels, width, height)
        val sheet = ReceiptDetector().find(sample.gray, sample.width, sample.height) ?: return null
        val sx = width.toFloat() / sample.width
        val sy = height.toFloat() / sample.height
        val corners = ReceiptCorners.find(sample.gray, sample.width, sample.height, sheet)
        if (corners != null) {
            for (i in corners.indices step 2) {
                corners[i] *= sx
                corners[i + 1] *= sy
            }
            rectify(pixels, width, height, corners)?.let { return it }
        }
        // A curled edge may not be a line. Keep a margin and avoid warping it.
        val pad = max(4, min(sheet.width, sheet.height) / 12)
        val l = ((sheet.left - pad) * sx).coerceAtLeast(0f)
        val t = ((sheet.top - pad) * sy).coerceAtLeast(0f)
        val r = ((sheet.right + pad) * sx).coerceAtMost(width.toFloat())
        val b = ((sheet.bottom + pad) * sy).coerceAtMost(height.toFloat())
        return rectify(pixels, width, height, floatArrayOf(l,t, r,t, r,b, l,b))?.copy(padded = true)
    }

    private data class Sample(val gray: IntArray, val width: Int, val height: Int)

    private fun luminance(pixels: IntArray, width: Int, height: Int): Sample {
        val scale = min(1.0, Sharpness.SAMPLE_SIZE.toDouble() / max(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val gray = IntArray(w * h)
        for (row in 0 until h) {
            val y = (row + .5) * height / h - .5
            for (col in 0 until w) {
                val rgb = if (scale == 1.0) pixels[row * w + col]
                    else sampleColor(pixels, width, height, (col + .5) * width / w - .5, y)
                gray[row * w + col] = (77 * ((rgb shr 16) and 255) +
                    150 * ((rgb shr 8) and 255) + 29 * (rgb and 255)) shr 8
            }
        }
        return Sample(gray, w, h)
    }

    internal fun rectify(pixels: IntArray, width: Int, height: Int, corners: FloatArray): Result? {
        if (corners.size != 8 || corners.any { !it.isFinite() }) return null
        val p = DoubleArray(8) { corners[it].toDouble() }
        for (i in p.indices step 2) {
            if (p[i] !in 0.0..width.toDouble() || p[i + 1] !in 0.0..height.toDouble()) return null
        }
        fun edge(i: Int, j: Int) = hypot(p[i] - p[j], p[i + 1] - p[j + 1])
        val top = edge(0, 2)
        val bottom = edge(6, 4)
        val left = edge(0, 6)
        val right = edge(2, 4)
        if (minOf(top, bottom, left, right) < 16) return null

        // Estimate proportions from both sides of the sheet, preserving the longer edge's detail.
        val w = sqrt(top * bottom)
        val h = sqrt(left * right)
        val scale = min(MAX_SIDE.toDouble(), maxOf(top, bottom, left, right)) / max(w, h)
        val outW = (w * scale).roundToInt()
        val outH = (h * scale).roundToInt()

        // Inverse homography: map each destination pixel centre to the quadrilateral.
        val dx1 = p[2] - p[4]
        val dx2 = p[6] - p[4]
        val dx3 = p[0] - p[2] + p[4] - p[6]
        val dy1 = p[3] - p[5]
        val dy2 = p[7] - p[5]
        val dy3 = p[1] - p[3] + p[5] - p[7]
        val det = dx1 * dy2 - dx2 * dy1
        if (det >= -1e-6) return null
        val g = (dx3 * dy2 - dx2 * dy3) / det
        val k = (dx1 * dy3 - dx3 * dy1) / det
        if (minOf(1 + g, 1 + k, 1 + g + k) <= .1) return null
        val a = p[2] * (1 + g) - p[0]
        val b = p[6] * (1 + k) - p[0]
        val d = p[3] * (1 + g) - p[1]
        val e = p[7] * (1 + k) - p[1]
        val output = IntArray(outW * outH)
        for (row in 0 until outH) {
            val v = (row + .5) / outH
            val x0 = b * v + p[0]
            val y0 = e * v + p[1]
            val divisor = 1 + k * v
            for (col in 0 until outW) {
                val u = (col + .5) / outW
                val factor = 1 / (divisor + g * u)
                output[row * outW + col] = sampleColor(pixels, width, height,
                    (x0 + a * u) * factor - .5, (y0 + d * u) * factor - .5)
            }
        }
        val checked = luminance(output, outW, outH)
        return Result(output, outW, outH, corners, Sharpness.check(checked.gray, checked.width, checked.height))
    }

    private fun sampleColor(pixels: IntArray, w: Int, h: Int, x: Double, y: Double): Int {
        val sx = x.coerceIn(0.0, w - 1.0)
        val sy = y.coerceIn(0.0, h - 1.0)
        val x0 = sx.toInt()
        val y0 = sy.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val weightX = ((sx - x0) * 256).roundToInt()
        val weightY = ((sy - y0) * 256).roundToInt()
        val upper = mix(pixels[y0 * w + x0], pixels[y0 * w + x1], weightX)
        val lower = mix(pixels[y1 * w + x0], pixels[y1 * w + x1], weightX)
        return mix(upper, lower, weightY)
    }

    // Lerp red and blue in parallel using the unused bits between their byte lanes.
    private fun mix(a: Int, b: Int, weight: Int): Int {
        val rb = ((a and 0xff00ff) * (256 - weight) + (b and 0xff00ff) * weight + 0x800080)
        val green = ((a and 0xff00) * (256 - weight) + (b and 0xff00) * weight + 0x8000)
        return 0xff000000.toInt() or ((rb ushr 8) and 0xff00ff) or ((green ushr 8) and 0xff00)
    }
}
