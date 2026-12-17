package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import kotlin.math.hypot

/** The three finder centres define the axes of a large QR symbol. No payload is read. */
internal class QrRegion private constructor(
    private val cx: Float, private val cy: Float,
    private val ux: Float, private val uy: Float, private val vx: Float, private val vy: Float
) {
    fun scaled(sx: Float, sy: Float) = QrRegion(cx * sx, cy * sy, ux / sx, uy / sy, vx / sx, vy / sy)

    fun contains(x: Int, y: Int): Boolean {
        val dx = x - cx
        val dy = y - cy
        return abs(dx * ux + dy * uy) <= 1f && abs(dx * vx + dy * vy) <= 1f
    }

    private class Finder(val x: Int, val y: Int, val module: Float, var hits: Int = 1)

    companion object {
        /** Scan a few rows per finder, then verify the 1:1:3:1:1 pattern vertically too. */
        fun find(gray: IntArray, w: Int, area: Paper): QrRegion? {
            val short = minOf(area.width, area.height)
            if (short < 64 || w <= 0 || area.left < 0 || area.top < 0 ||
                area.right > w || area.bottom > gray.size / w) return null
            val threshold = inkThreshold(gray, w, area) ?: return null
            val marks = finders(gray, w, area, threshold)
            // Bound the triplet search on textured backgrounds.
            val strong = marks.filter { it.hits >= 2 }.sortedByDescending { it.hits }.take(12)
            for (a in strong) for (b in strong) for (c in strong) {
                if (a === b || a === c || b === c) continue
                fromTriangle(a, b, c, short)?.let { return it }
            }
            return null
        }

        private fun inkThreshold(gray: IntArray, w: Int, area: Paper): Int? {
            val bins = IntArray(256)
            var count = 0
            for (y in area.top until area.bottom step 4) for (x in area.left until area.right step 4) {
                bins[gray[y * w + x]]++
                count++
            }
            fun level(rank: Int): Int {
                var n = 0
                for (i in bins.indices) {
                    n += bins[i]
                    if (n >= rank) return i
                }
                return 255
            }
            val white = level(count * 9 / 10)
            val black = level(count / 20)
            if (white - black < 40) return null
            return (white + black) / 2
        }

        private fun finders(gray: IntArray, w: Int, area: Paper, threshold: Int): List<Finder> {
            val marks = ArrayList<Finder>()
            val runs = IntArray(5)
            val cross = IntArray(5)
            for (y in area.top until area.bottom step 3) {
                runs.fill(0)
                var start = area.left
                var dark = gray[y * w + start] < threshold
                for (x in area.left + 1 until area.right) {
                    if ((gray[y * w + x] < threshold) == dark) continue
                    runs.copyInto(runs, 0, 1)
                    runs[4] = x - start
                    start = x
                    dark = !dark
                    if (dark || runs[2] < 6) continue
                    val module = moduleSize(runs) ?: continue
                    val cx = x - runs[4] - runs[3] - runs[2] / 2
                    // Walk out from the black core to both outer dark rings.
                    var top = y
                    cross[2] = 1
                    for (step in -1..1 step 2) {
                        var row = y + step
                        for (k in 0..2) {
                            val first = row
                            while (row in area.top until area.bottom &&
                                (gray[row * w + cx] < threshold) == (k != 1) &&
                                abs(row - y) < 7 * module) row += step
                            val length = abs(row - first)
                            if (k == 0 && step < 0) top -= length
                            if (k == 0) cross[2] += length else cross[2 + step * k] = length
                        }
                    }
                    val vertical = moduleSize(cross) ?: continue
                    if (abs(vertical - module) > module * .3f) continue
                    val cy = top + cross[2] / 2
                    val near = marks.find { abs(it.x - cx) <= module && abs(it.y - cy) <= module }
                    if (near != null) near.hits++
                    else if (marks.size < 64) marks.add(Finder(cx, cy, (module + vertical) / 2))
                }
            }
            return marks
        }

        // The finder centres form a near-isosceles right triangle. Map both
        // legs to the axes of a unit square so the mask follows tilted paper.
        private fun fromTriangle(a: Finder, b: Finder, c: Finder, short: Int): QrRegion? {
            val ux = (b.x - a.x).toFloat()
            val uy = (b.y - a.y).toFloat()
            val vx = (c.x - a.x).toFloat()
            val vy = (c.y - a.y).toFloat()
            val u = hypot(ux, uy)
            val v = hypot(vx, vy)
            val module = (a.module + b.module + c.module) / 3
            if (minOf(u, v) < maxOf(13 * module, short * .20f) ||
                abs(u - v) > .15f * u || abs(ux * vx + uy * vy) > .15f * u * v ||
                maxOf(a.module, b.module, c.module) > 1.4f * minOf(a.module, b.module, c.module)) return null
            // A finder spans seven modules. Leave one extra module at each edge.
            val det = ux * vy - uy * vx
            val su = 2 * u / (u + 9 * module) / det
            val sv = 2 * v / (v + 9 * module) / det
            return QrRegion((b.x + c.x) / 2f, (b.y + c.y) / 2f, vy * su, -vx * su, -uy * sv, ux * sv)
        }

        private fun moduleSize(runs: IntArray): Float? {
            val unit = runs.sum() / 7f
            if (unit < 2 || abs(runs[2] - 3 * unit) > unit) return null
            for (i in runs.indices) if (i != 2 && abs(runs[i] - unit) > unit * .55f) return null
            return unit
        }
    }
}
