package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import kotlin.math.max
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video

/** One instance per analyzer. Only JVM buffers survive a frame. */
internal class ReceiptMotion(private val useOpenCv: Boolean = true) {
    private var previous = IntArray(0)
    private var pixels = ByteArray(0)
    private var reference = ByteArray(0)
    private var referenceArea: Paper? = null
    private var referencePoints = emptyArray<Point>()
    private var width = 0
    private var previousBox: Paper? = null

    var outlineChanged = false
        private set

    /** A hint for retaining a pending AF request. Never counts as a steady frame. */
    var focusBreathing = false
        private set

    fun reset() {
        referenceArea = null
        previousBox = null
        outlineChanged = false
        focusBreathing = false
    }

    fun steady(gray: IntArray, w: Int, h: Int, box: Paper): Boolean {
        require(gray.size == w * h)
        if (previous.size != gray.size || width != w) {
            previous = IntArray(gray.size)
            width = w
            reset()
        }
        val old = previousBox
        outlineChanged = false
        val steady = when {
            old == null -> false
            sameSpan(old.left - box.left, old.right - box.right, box.width) &&
                sameSpan(old.top - box.top, old.bottom - box.bottom, box.height) -> compare(gray, box)
            // Focus and exposure can expand or shrink the outline even on long rolls.
            // Compare only the shared interior at fixed sensor coordinates.
            box.width < w && box.height < h &&
                old.width < w && old.height < h &&
                centeredResize(old.left - box.left, old.right - box.right, box.width) &&
                centeredResize(old.top - box.top, old.bottom - box.bottom, box.height) ->
                compare(gray, Paper(max(old.left, box.left), max(old.top, box.top),
                    minOf(old.right, box.right), minOf(old.bottom, box.bottom)))
            else -> {
                outlineChanged = true
                false
            }
        }
        focusBreathing = !steady && old != null &&
            abs(old.left - box.left) <= 2 && abs(old.right - box.right) <= 2 &&
            abs(old.top - box.top) <= 2 && abs(old.bottom - box.bottom) <= 2 &&
            sharpnessChangedInPlace(gray, box)
        // Anchor the entire stability window to one frame. A series of tiny
        // steps in the same direction must not pass as hand tremor.
        if (!steady) {
            referenceArea = null
            gray.copyInto(previous)
            previousBox = box
        }
        return steady
    }

    // A torch reflection can move one detected boundary on an otherwise stationary
    // sheet. Allow modest one-sided jitter only if the print itself stays still.
    private fun sameSpan(start: Int, end: Int, length: Int): Boolean {
        val a = abs(start)
        val b = abs(end)
        return minOf(a, b) <= 4 && maxOf(a, b) <= (length / 16).coerceIn(4, 24)
    }

    private fun centeredResize(start: Int, end: Int, length: Int): Boolean =
        abs(start + end) <= 6 && max(abs(start), abs(end)) <= (length / 10).coerceIn(4, 20)

    // During a focus sweep the fine edges can disappear while the text blocks remain
    // in the same places. Compare both scales only on an otherwise rejected frame.
    private fun sharpnessChangedInPlace(gray: IntArray, box: Paper): Boolean {
        val dx = max(1, box.width / 12)
        val dy = max(1, box.height / 12)
        var cells = 0
        var a = 0.0
        var b = 0.0
        var aa = 0.0
        var bb = 0.0
        var ab = 0.0
        var detailA = 0.0
        var detailB = 0.0
        for (y in box.top + dy..box.bottom - dy - 8 step 8) {
            for (x in box.left + dx..box.right - dx - 8 step 8) {
                var before = 0
                var after = 0
                for (j in y until y + 8 step 2) for (k in x until x + 8 step 2) {
                    val i = j * width + k
                    before += previous[i]
                    after += gray[i]
                    val ax = previous[i] - previous[i + 1]
                    val ay = previous[i] - previous[i + width]
                    val bx = gray[i] - gray[i + 1]
                    val by = gray[i] - gray[i + width]
                    detailA += ax * ax + ay * ay
                    detailB += bx * bx + by * by
                }
                cells++
                a += before
                b += after
                aa += before * before
                bb += after * after
                ab += before * after
            }
        }
        if (cells < 9 || minOf(detailA, detailB) <= 0) return false
        // Correlation of the 16-sample cell sums, independent of mean illumination.
        val spreadA = aa - a * a / cells
        val spreadB = bb - b * b / cells
        val covariance = ab - a * b / cells
        if (minOf(spreadA, spreadB) < cells * 16.0 * 16 * 3 * 3 || covariance <= 0 ||
            covariance * covariance < .90 * .90 * spreadA * spreadB) return false
        // Normalize edge energy so changes of global contrast do not resemble autofocus.
        val fineA = detailA / spreadA
        val fineB = detailB / spreadB
        return maxOf(fineA, fineB) >= 1.6 * minOf(fineA, fineB)
    }

    private fun compare(gray: IntArray, box: Paper): Boolean {
        // Use the same coordinates in both frames so a moving crop cannot cancel motion.
        val dx = max(1, box.width / 12)
        val dy = max(1, box.height / 12)
        val area = Paper(box.left + dx, box.top + dy, box.right - dx, box.bottom - dy)
        if (useOpenCv && OpenCvRuntime.available) {
            track(gray, area)?.let { return it }
        }

        // Compare local contrast at strokes. Blank margins and exposure offsets
        // should have little influence even if the sheet fills the whole view.
        if (matchesEdges(gray, area, 0)) return true
        // When optical flow is unavailable, allow one common pixel offset
        // for the whole print. Independent offsets could hide changed text.
        if (area.width < 5 || area.height < 5) return false
        val inner = Paper(area.left + 1, area.top + 1, area.right - 1, area.bottom - 1)
        for (y in -1..1) for (x in -1..1) {
            if ((x != 0 || y != 0) && matchesEdges(gray, inner, y * width + x)) return true
        }
        return false
    }

    private fun matchesEdges(gray: IntArray, area: Paper, offset: Int): Boolean {
        var edges = 0
        var changed = 0
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val i = y * width + x
            val j = i + offset
            val gx = previous[i] - previous[i - 1]
            val gy = previous[i] - previous[i - width]
            val nx = gray[j] - gray[j - 1]
            val ny = gray[j] - gray[j - width]
            if (max(max(abs(gx), abs(gy)), max(abs(nx), abs(ny))) < 24) continue
            edges++
            if (abs(gx - nx) > 22 || abs(gy - ny) > 22) changed++
            // Discard implausible offsets early on a moving frame.
            if (offset != 0 && edges == 128 && changed > 96) return false
        }
        return edges >= 24 && changed * 4 <= edges
    }

    /** Null means too few trustworthy correspondences to judge the frame. */
    private fun track(gray: IntArray, area: Paper): Boolean? {
        val mats = ArrayList<Mat>(7)
        fun <T : Mat> T.keep() = apply { mats.add(this) }
        val count = area.width * area.height
        fun copy(source: IntArray, buffer: ByteArray) {
            var n = 0
            for (y in area.top until area.bottom) for (x in area.left until area.right) {
                buffer[n++] = source[y * width + x].toByte()
            }
        }
        fun mat(buffer: ByteArray) = Mat(area.height, area.width, CvType.CV_8UC1).keep().apply {
            put(0, 0, buffer, 0, count)
        }
        try {
            // Cache only Java data. Dropping an analyzer never leaves native storage pinned.
            val rebuild = referenceArea != area
            if (rebuild) {
                referenceArea = null
                if (reference.size < count) reference = ByteArray(gray.size)
                copy(previous, reference)
            }
            if (!rebuild && referencePoints.size < 8) return null
            val before = mat(reference)
            if (rebuild) {
                val corners = MatOfPoint().keep()
                Imgproc.goodFeaturesToTrack(before, corners, 64, 0.02, 6.0)
                referencePoints = if (corners.rows() < 8) emptyArray() else corners.toArray()
                referenceArea = area
                if (referencePoints.isEmpty()) return null
            }
            if (pixels.size < count) pixels = ByteArray(gray.size)
            copy(gray, pixels)
            val start = MatOfPoint2f().keep()
            start.fromArray(*referencePoints)
            val end = MatOfPoint2f().keep()
            val status = MatOfByte().keep()
            val error = MatOfFloat().keep()
            Video.calcOpticalFlowPyrLK(before, mat(pixels), start, end, status, error)
            val from = referencePoints
            val to = end.toArray()
            val found = status.toArray()
            val loss = error.toArray()
            var reliable = 0
            var still = 0
            for (i in from.indices) {
                if (found[i].toInt() == 0 || loss[i] > 20f) continue
                reliable++
                val dx = to[i].x - from[i].x
                val dy = to[i].y - from[i].y
                if (dx * dx + dy * dy <= 2.5 * 2.5) still++
            }
            if (reliable < 8 || reliable * 2 < from.size) return null
            return still * 3 >= reliable * 2
        } catch (_: CvException) {
            return null
        } catch (_: LinkageError) {
            return null
        } finally {
            mats.forEach { it.release() }
        }
    }
}
