package dev.vlad.receipts

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
        val warp = safeCorners(sample.gray, sample.width, sample.height, sheet, width, height, MAX_SIDE)
        if (warp != null) rectify(pixels, width, height, warp)?.let { return it }
        val crop = sheet.withMargin(sample.width, sample.height, width, height)
        return rectify(pixels, width, height, ReceiptWarp(crop.corners(), crop.width, crop.height))
            ?.copy(padded = true)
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

    internal fun rectify(pixels: IntArray, width: Int, height: Int, warp: ReceiptWarp): Result? {
        val corners = warp.corners
        if (corners.size != 8 || corners.any { !it.isFinite() }) return null
        for (i in corners.indices step 2) {
            if (corners[i] !in 0f..width.toFloat() || corners[i + 1] !in 0f..height.toFloat()) return null
        }
        val outW = warp.width
        val outH = warp.height
        if (outW !in 16..MAX_SIDE || outH !in 16..MAX_SIDE) return null
        val projection = Projection(corners)
        if (!projection.valid) return null
        val output = IntArray(outW * outH)
        for (row in 0 until outH) {
            val v = (row + .5) / outH
            val x0 = projection.b * v + projection.x0
            val y0 = projection.e * v + projection.y0
            val divisor = 1 + projection.k * v
            for (col in 0 until outW) {
                val u = (col + .5) / outW
                val factor = 1 / (divisor + projection.g * u)
                output[row * outW + col] = sampleColor(pixels, width, height,
                    (x0 + projection.a * u) * factor - .5, (y0 + projection.d * u) * factor - .5)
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
