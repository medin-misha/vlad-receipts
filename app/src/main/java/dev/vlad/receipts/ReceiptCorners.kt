package dev.vlad.receipts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Fits the paper, not the text. Coordinates are pixel boundaries in TL, TR, BR, BL order. */
object ReceiptCorners {
    /** A hand can join the paper to the frame. Estimate each affected side
     * from the visible runs, before requiring an unobstructed outer margin. */
    internal fun withoutProtrusions(
        gray: IntArray, w: Int, box: ReceiptDetector.Paper, threshold: Int, curved: Boolean = false
    ): ReceiptDetector.Paper? {
        val short = min(box.width, box.height)
        val tolerance = max(1.75, short * .008)
        // Preserve ordinary curls and small bends, even on an otherwise straight side.
        val minimum = max(8, short / 12)
        fun inset(start: Int, along: Int, across: Int, length: Int, depth: Int): Int {
            val samples = IntArray(length)
            var near = 0
            for (i in samples.indices) {
                val origin = start + i * along
                var d = 0
                while (d < depth / 2 && gray[origin + d * across] <= threshold) d++
                if (d < minimum && ++near >= length * .4) return 0
                samples[i] = if (d < depth / 2) d else -1
            }
            if (curved) {
                // A short run reaching the rim may be a finger. A true clipped
                // curve approaches it gradually, leaving samples at depths 1, 2, ...
                var contact = 0
                var visible = 0
                var distance = depth
                for (d in samples) {
                    if (d == 0) contact++
                    if (d > 0) {
                        visible++
                        distance = min(distance, d)
                    }
                }
                if (contact == 0 || contact * 4 > length || visible < length / 2) return 0
                return if (distance >= minimum) distance else 0
            }
            val line = fit(samples, tolerance) ?: return 0
            // Round outward at the farther tip, including a tip hidden by a finger.
            val distance = line.intercept + min(0.0, length * line.slope)
            return if (distance >= minimum) distance.toInt() else 0
        }
        val origin = box.top * w + box.left
        val left = if (curved && box.left != 0) 0 else inset(origin, w, 1, box.height, box.width)
        val right = if (curved && box.right != w) 0 else inset(origin + box.width - 1, w, -1, box.height, box.width)
        val top = if (curved && box.top != 0) 0 else inset(origin, 1, w, box.width, box.height)
        val bottom = if (curved && box.bottom != gray.size / w) 0 else
            inset(origin + (box.height - 1) * w, 1, -w, box.width, box.height)
        if (left + right + top + bottom == 0) return null
        return ReceiptDetector.Paper(box.left + left, box.top + top, box.right - right, box.bottom - bottom)
    }

    internal class Edges(
        val left: IntArray, val right: IntArray, val top: IntArray, val bottom: IntArray,
        val threshold: Int, val contrast: Int
    )

    internal fun sampleEdges(gray: IntArray, w: Int, h: Int, sheet: ReceiptDetector.Paper, minThreshold: Int): Edges? {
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
        // A lit strip beside the paper can be brighter than the median rim.
        val threshold = max(minThreshold, (white + background) / 2)

        // Horizontal edges are y(x), vertical edges are x(y), so no vertical slopes divide by zero.
        fun edge(length: Int, depth: Int, along: Int, across: Int, reverse: Boolean): IntArray {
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
            return samples
        }

        return Edges(edge(height, width, w, 1, false), edge(height, width, w, 1, true),
            edge(width, height, 1, w, false), edge(width, height, 1, w, true), threshold, contrast)
    }

    internal data class Vertex(val x: Float, val y: Float, val horizontalSlope: Float, val verticalSlope: Float)

    /** Fit the two short stretches of paper meeting at each tip independently.
     * A bowed edge or one hidden tip must not move the other three markers. */
    internal fun guideVertices(gray: IntArray, w: Int, h: Int, sheet: ReceiptDetector.Paper): List<Vertex?>? {
        val edges = sampleEdges(gray, w, h, sheet, 0) ?: return null
        val span = (min(sheet.width, sheet.height) / 4).coerceIn(10, 96)
        val tolerance = max(1.5, span * .025)

        // The first point reached by a diagonal sweep is near the actual tip,
        // even when the two extrema of the enclosing box belong to different tips.
        fun seed(samples: IntArray, reverse: Boolean, far: Boolean): Int? {
            var best = Int.MAX_VALUE
            var index: Int? = null
            for (i in 1 until samples.lastIndex) {
                val v = samples[i]
                if (v < 0 || samples[i - 1] < 0 || samples[i + 1] < 0 ||
                    abs(v - samples[i - 1]) > 2 || abs(v - samples[i + 1]) > 2) continue
                val score = (if (reverse) -i else i) + (if (far) -v else v)
                if (score < best) {
                    best = score
                    index = i
                }
            }
            return index
        }

        fun localLine(samples: IntArray, start: Int, reverse: Boolean): Line? {
            val first = if (reverse) start - span + 1 else start
            if (first < 0 || first + span > samples.size) return null
            val line = fit(samples.copyOfRange(first, first + span), tolerance) ?: return null
            return Line(line.slope, line.intercept - first * line.slope)
        }

        fun vertex(left: Boolean, top: Boolean): Vertex? {
            val row = if (top) edges.top else edges.bottom
            val column = if (left) edges.left else edges.right
            val sx = seed(row, !left, !top) ?: return null
            val sy = seed(column, !top, !left) ?: return null
            val horizontal = localLine(row, sx, !left) ?: return null
            val vertical = localLine(column, sy, !top) ?: return null
            val determinant = 1 - vertical.slope * horizontal.slope
            if (determinant < .5) return null
            val x = (vertical.intercept + vertical.slope * horizontal.intercept) / determinant
            val y = horizontal.intercept + horizontal.slope * x
            val slack = max(5.0, span * .15)
            if (abs(x - sx - .5) > slack || abs(y - sy - .5) > slack ||
                x !in -2.0..sheet.width + 2.0 || y !in -2.0..sheet.height + 2.0) return null
            return Vertex(sheet.left + x.toFloat(), sheet.top + y.toFloat(),
                horizontal.slope.toFloat(), vertical.slope.toFloat())
        }
        return List(4) { i -> vertex(i == 0 || i == 3, i < 2) }.takeIf { it.any { p -> p != null } }
    }

    fun find(gray: IntArray, w: Int, h: Int, sheet: ReceiptDetector.Paper, minThreshold: Int = 0): FloatArray? {
        val edges = sampleEdges(gray, w, h, sheet, minThreshold) ?: return null
        return find(edges, w, h, sheet)
    }

    internal fun find(edges: Edges, w: Int, h: Int, sheet: ReceiptDetector.Paper): FloatArray? {
        val width = sheet.width
        val height = sheet.height
        val tolerance = max(1.75, min(width, height) * 0.008)
        val left = fit(edges.left, tolerance) ?: return null
        val right = fit(edges.right, tolerance) ?: return null
        val top = fit(edges.top, tolerance) ?: return null
        val bottom = fit(edges.bottom, tolerance) ?: return null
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

    /** A torch can make the table brighter than either end of a narrow roll.
     * Fit both long edges from local transitions, then verify the two ends
     * independently. All four lines must cross inside the sensor. */
    internal fun litRoll(
        gray: IntArray, w: Int, h: Int, pool: ReceiptDetector.Paper
    ): ReceiptDetector.Paper? {
        val horizontal = w > h
        val across = if (horizontal) w else 1
        val along = if (horizontal) 1 else w
        val width = min(w, h)
        val height = max(w, h)
        val start = if (horizontal) pool.left else pool.top
        val end = if (horizontal) pool.right else pool.bottom
        val length = end - start
        if (length < height * .55 || length < 200 || start < 5 || end > height - 5) return null

        // Require a sustained light side of a step. An individual bright
        // pixel on wood and the reverse edge of a letter do not define paper.
        fun edge(base: Int, stride: Int, from: Int, to: Int): Int {
            val step = if (from < to) 1 else -1
            val d = step * stride
            var peak = 0
            for (p in min(from, to)..max(from, to) step 3)
                peak = max(peak, gray[base + p * stride])
            val floor = max(135, peak - 32)
            var p = from
            while (p != to) {
                val i = base + p * stride
                if (gray[i] >= floor && gray[i + d] >= floor && gray[i + 2 * d] >= floor &&
                    gray[i] + gray[i + d] + gray[i + 2 * d] -
                    gray[i - 2 * d] - gray[i - 3 * d] - gray[i - 4 * d] >= 60)
                    return if (step > 0) p else p + 1
                p += step
            }
            return -1
        }
        fun Line.at(index: Int) = (intercept + index * slope).toInt()
        fun side(from: Int) = fit(IntArray(length) { i ->
            edge((start + i) * along, across, from, width / 2)
        }, max(2.5, width * .006))
        val left = side(4) ?: return null
        val right = side(width - 5) ?: return null
        val span = right.at(length / 2) - left.at(length / 2)
        if (span !in 48..length / 3 || abs(left.slope - right.slope) > .08) return null
        val inset = span / 10
        val count = span - 2 * inset
        val radius = min(length / 6, span / 2)
        fun tip(top: Boolean): Line? {
            val origin = left.at(if (top) 0 else length) + inset
            if (origin < 0 || origin + count > width) return null
            val from = if (top) max(4, start - radius) else min(height - 5, end + radius)
            val to = if (top) start + radius else end - radius
            val line = fit(IntArray(count) { i ->
                edge((origin + i) * across, along, from, to)
            }, max(3.0, span * .025)) ?: return null
            if (abs(line.slope) > .25) return null
            return Line(line.slope, line.intercept - origin * line.slope)
        }
        val top = tip(true) ?: return null
        val bottom = tip(false) ?: return null
        val y0 = min(top.at(left.at(0)), top.at(right.at(0))) - 2
        val y1 = max(bottom.at(left.at(length)), bottom.at(right.at(length))) + 3
        val x0 = min(left.at(y0 - start), left.at(y1 - start)) - 2
        val x1 = max(right.at(y0 - start), right.at(y1 - start)) + 3
        if (x0 < 3 || x1 > width - 3 || y0 < 3 || y1 > height - 3 ||
            y1 - y0 < height * .55 || x1 - x0 > (y1 - y0) / 3) return null
        return if (horizontal) ReceiptDetector.Paper(y0, x0, y1, x1)
            else ReceiptDetector.Paper(x0, y0, x1, y1)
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
