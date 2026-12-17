package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import kotlin.math.abs
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Two upright tripod shots. Never warp a digit or blend two strokes. */
internal fun stackFocus(first: Bitmap, second: Bitmap): Bitmap? {
    if (first === second || first.isRecycled || second.isRecycled || !OpenCvRuntime.available) return null
    val w = first.width
    val h = first.height
    if (w != second.width || h != second.height || w < 120 || h < 480 || h < w) return null
    val mats = ArrayList<Mat>()
    fun gray(source: Bitmap) = Mat().apply {
        mats.add(this)
        Utils.bitmapToMat(source, this)
        Imgproc.cvtColor(this, this, Imgproc.COLOR_RGBA2GRAY)
    }

    var pending: Bitmap? = null
    try {
        val a = gray(first)
        val b = gray(second)
        val line = ByteArray(w)
        val cut = focusGap(h) { y ->
            a.get(y, 0, line) == w && blankPaper(line) &&
                b.get(y, 0, line) == w && blankPaper(line)
        } ?: return null
        val top = focusWinner(a, b, 0, cut) ?: return null
        if (top == 0 || focusWinner(a, b, cut, h) != -top) return null

        val upper = if (top > 0) first else second
        val lower = if (top > 0) second else first
        pending = upper.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val area = Rect(0, cut, w, h)
        Canvas(pending).drawBitmap(lower, area, area, null)
        return pending.also { pending = null }
    } catch (_: Exception) {
        return null
    } catch (_: LinkageError) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        mats.forEach { it.release() }
        pending?.recycle()
    }
}

// Permit dark tabletop on either side, but no ink inside the bright span.
internal fun blankPaper(line: ByteArray): Boolean {
    fun gray(x: Int) = line[x].toInt() and 255
    val paper = line.indices.maxOf { gray(it) }
    if (paper < 150) return false
    val left = line.indices.first { gray(it) >= paper - 24 }
    val right = line.indices.last { gray(it) >= paper - 24 }
    if (right - left < line.size / 4 || line.size / 2 !in left..right) return false
    return (left..right).all { gray(it) >= paper - 24 }
}

/** Search disjoint windows so two boundaries can never use the same gap. */
internal fun focusCuts(height: Int, count: Int, blank: (Int) -> Boolean): IntArray? {
    val cuts = IntArray(count + 1)
    cuts[count] = height
    for (i in 1 until count) {
        cuts[i] = focusGap(height, height * i / count, height / (2 * count), blank) ?: return null
    }
    return cuts
}

internal fun focusGap(
    height: Int, center: Int = height / 2, window: Int = height / 6, blank: (Int) -> Boolean
): Int? {
    val radius = maxOf(3, height / 640)
    var run = 0
    var best: Int? = null
    for (y in center - window until center + window) {
        run = if (blank(y)) run + 1 else 0
        val cut = y + 1 - radius
        if (run >= 2 * radius && (best == null || abs(cut - center) < abs(best - center))) {
            best = cut
        }
    }
    return best
}

/** Null means the print could not be matched. Zero means no decisive improvement. */
internal fun focusWinner(a: Mat, b: Mat, start: Int, end: Int, sigma: Double = 2.0): Int? {
    val columns = maxOf(1, a.cols() / 160)
    val rows = maxOf(2, (end - start) / 160)
    val scratch = ArrayList<Mat>(3)
    fun buffer() = Mat().apply { scratch.add(this) }
    val votes = FocusVotes()
    val buffers = SharpnessBuffers()
    fun score(tile: Mat) = zoneScore(buffers.directionalEdges(tile), buffers.laplacianVariance(tile))
    try {
        val softA = buffer()
        val softB = buffer()
        val correlation = buffer()
        val kernel = Size(6 * sigma + 1, 6 * sigma + 1)
        for (row in 0 until rows) for (col in 0 until columns) {
            fun Mat.tile() = submat(start + row * (end - start) / rows,
                start + (row + 1) * (end - start) / rows,
                col * cols() / columns, (col + 1) * cols() / columns)
            val x = a.tile()
            var y: Mat? = null
            try {
                y = b.tile()
                // Compare at zero displacement. A changed price can occupy only a few
                // pixels, so also bound the worst local residual after smoothing.
                Imgproc.GaussianBlur(x, softA, kernel, sigma)
                Imgproc.GaussianBlur(y, softB, kernel, sigma)
                if (Core.norm(softA, softB, Core.NORM_INF) > 24) return null
                val first = score(x)
                val second = score(y)
                if (maxOf(first, second) == 0.0) continue
                Imgproc.matchTemplate(softA, softB, correlation, Imgproc.TM_CCOEFF_NORMED)
                if (!votes.add(row, first, second, correlation[0, 0][0])) return null
            } finally {
                x.release()
                y?.release()
            }
        }
        return votes.winner()
    } finally {
        buffers.close()
        scratch.forEach { it.release() }
    }
}

internal class FocusVotes {
    private var votes = 0
    private var lastRow = -1

    // Visit tiles in row order. One wide logo must not decide a whole half.
    fun add(row: Int, first: Double, second: Double, correlation: Double): Boolean {
        if (correlation !in .985..1.0) return false
        if (maxOf(first, second) < 38 || abs(first - second) < 8) return true
        if (minOf(first, second) == 0.0) return false
        val vote = if (first > second) 1 else -1
        if (votes * vote < 0) return false
        if (row != lastRow) votes += vote
        lastRow = row
        return true
    }

    fun winner(): Int = if (abs(votes) >= 2) votes.compareTo(0) else 0
}
