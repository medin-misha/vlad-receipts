package dev.vlad.receipts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Fits the paper, not the text. Coordinates are pixel boundaries in TL, TR, BR, BL order. */
object ReceiptCorners {
    fun find(gray: IntArray, w: Int, h: Int, sheet: ReceiptDetector.Paper): FloatArray? {
        require(gray.size == w * h)
        val width = sheet.width
        val height = sheet.height
        if (min(width, height) < 32 || sheet.left < 2 || sheet.top < 2 ||
            sheet.right > w - 2 || sheet.bottom > h - 2) return null

        val origin = sheet.top * w + sheet.left
        // Estimate contrast locally, including a narrow band just outside the bounding box.
        val outside = IntArray(256)
        val inside = IntArray(256)
        for (y in 0 until height) {
            val row = origin + y * w
            outside[gray[row - 2]]++
            outside[gray[row + width + 1]]++
            for (x in 0 until width) inside[gray[row + x]]++
        }
        for (x in 0 until width) {
            outside[gray[origin + x - 2 * w]]++
            outside[gray[origin + x + (height + 1) * w]]++
        }
        val background = quantile(outside, width + height)
        val white = quantile(inside, width * height * 3 / 4)
        val contrast = white - background
        if (contrast < 3) return null
        val transition = (contrast / 2).coerceIn(2, 12)
        val threshold = (white + background) / 2
        val tolerance = max(1.75, min(width, height) * 0.008)

        // Horizontal edges are y(x), vertical edges are x(y), so no vertical slopes divide by zero.
        fun edge(length: Int, depth: Int, along: Int, across: Int, reverse: Boolean): Line? {
            val step = if (reverse) -across else across
            val start = if (reverse) origin + (depth - 1) * across else origin
            val samples = IntArray(length) { -1 }
            for (i in samples.indices) {
                var j = start + i * along
                for (d in 0 until depth / 2) {
                    if (gray[j] > threshold && gray[j - step] <= threshold &&
                        gray[j + step] > threshold && gray[j + 2 * step] > threshold &&
                        gray[j + 2 * step] - gray[j - 2 * step] >= transition) {
                        samples[i] = if (reverse) depth - d else d
                        break
                    }
                    j += step
                }
            }
            return fit(samples, tolerance)
        }

        val left = edge(height, width, w, 1, false) ?: return null
        val right = edge(height, width, w, 1, true) ?: return null
        val top = edge(width, height, 1, w, false) ?: return null
        val bottom = edge(width, height, 1, w, true) ?: return null
        val corners = FloatArray(8)
        val margin = tolerance * 2
        for (i in 0..3) {
            val onLeft = i == 0 || i == 3
            val onTop = i < 2
            val vertical = if (onLeft) left else right
            val horizontal = if (onTop) top else bottom
            val determinant = 1 - vertical.slope * horizontal.slope
            if (determinant < .5) return null
            val x = (vertical.intercept + vertical.slope * horizontal.intercept) / determinant
            val y = horizontal.intercept + horizontal.slope * x
            if (x !in -margin..width + margin || y !in -margin..height + margin ||
                (if (onLeft) x else width - x) > width * .42 ||
                (if (onTop) y else height - y) > height * .42) return null
            corners[2 * i] = (sheet.left + x).toFloat()
            corners[2 * i + 1] = (sheet.top + y).toFloat()
        }
        // Extrapolation beyond the image or a fit to an interior printing column is unsafe.
        val slack = max(margin, min(width, height) * .04)
        if (min(corners[0], corners[6]) !in 0.0..sheet.left + slack ||
            min(corners[1], corners[3]) !in 0.0..sheet.top + slack ||
            max(corners[2], corners[4]) !in sheet.right - slack..w.toDouble() ||
            max(corners[5], corners[7]) !in sheet.bottom - slack..h.toDouble()) return null
        return corners
    }

    private fun quantile(histogram: IntArray, rank: Int): Int {
        var count = 0
        for (i in histogram.indices) {
            count += histogram[i]
            if (count >= rank) return i
        }
        return 255
    }

    private data class Line(val slope: Double, val intercept: Double)

    private fun fit(samples: IntArray, tolerance: Double): Line? {
        // Test a bounded, deterministic set of well-separated pairs. This tolerates corners,
        // creases and isolated reflections that would bias a fit over the entire contour.
        val step = max(1, samples.size / 24)
        var most = 0
        var best: Line? = null
        for (a in samples.indices step step) {
            if (samples[a] < 0) continue
            for (b in a + samples.size / 4 until samples.size step step) {
                if (samples[b] < 0) continue
                val m = (samples[b] - samples[a]).toDouble() / (b - a)
                if (abs(m) > .9) continue
                val c = samples[a] - m * (a + .5)
                val count = samples.indices.count { i ->
                    samples[i] >= 0 && abs(samples[i] - (m * (i + .5) + c)) <= tolerance
                }
                if (count > most) {
                    most = count
                    best = Line(m, c)
                }
            }
        }
        if (most < samples.size * .52) return null
        val line = best ?: return null
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        for (i in samples.indices) {
            val x = i + .5
            val y = samples[i]
            if (y < 0 || abs(y - (line.slope * x + line.intercept)) > tolerance) continue
            sx += x
            sy += y
            sxx += x * x
            sxy += x * y
        }
        val slope = (most * sxy - sx * sy) / (most * sxx - sx * sx)
        return Line(slope, (sy - slope * sx) / most)
    }
}
