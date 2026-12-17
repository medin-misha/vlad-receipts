package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import dev.vlad.receipts.ReceiptDetector.Paper
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/** Keep the best original intact until the composite itself passes the normal checks. */
internal fun adaptiveStack(
    best: Scan, others: List<ByteBuffer>, decode: (ByteBuffer) -> Scan, sweep: FocusSweep? = null
): Scan {
    var composite: Bitmap? = null
    try {
        for (bytes in others) {
            val donor = try {
                decode(bytes.duplicate())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            try {
                if (donor.quality == Quality.CLIPPED) continue
                val improved = sharperBands(composite ?: best.image, donor.image, sweep) ?: continue
                composite?.recycle()
                composite = improved
            } finally {
                donor.release()
            }
        }
        val image = composite ?: return best
        val merged = automaticScan(image, checkFrame = sweep == null, retainAnalysis = true, sweep = sweep)
        composite = null
        if (merged.quality == Quality.CLEAR && merged.score > 0 &&
            (best.quality != Quality.CLEAR || merged.score >= best.score)) {
            // Donors are registered to the winning JPEG without changing its canvas.
            merged.outline = best.outline
            best.release()
            return merged
        }
        merged.release()
    } catch (cancelled: CancellationException) {
        best.release()
        throw cancelled
    } catch (_: Exception) {
        // An optional exposure must never discard a usable original.
    } catch (_: OutOfMemoryError) {
        // The camera may have consumed the remaining heap during a burst.
    } finally {
        composite?.recycle()
    }
    return best
}

/** Only permit a small integer translation between exposures. */
internal fun sharperBands(base: Bitmap, donor: Bitmap, sweep: FocusSweep? = null): Bitmap? {
    val horizontal = sweep?.horizontal == true
    val w = if (horizontal) base.height else base.width
    val h = if (horizontal) base.width else base.height
    val paper = sweep?.paper(w, h) ?: Paper(0, 0, w, h)
    val count = sweep?.targets?.size ?: 3
    val limit = minOf(20, w / 40, h / 80)
    if (w < 160 || h < 720 || paper.width < 48 || paper.height < count * 80 ||
        abs(base.width - donor.width) > limit || abs(base.height - donor.height) > limit) return null
    val mats = ArrayList<Mat>()
    fun Mat.keep() = apply { mats.add(this) }
    fun gray(bitmap: Bitmap) = Mat().keep().apply {
        Utils.bitmapToMat(bitmap, this)
        Imgproc.cvtColor(this, this, Imgproc.COLOR_RGBA2GRAY)
        if (horizontal) Core.transpose(this, this)
    }
    var pending: Bitmap? = null
    try {
        val a = gray(base)
        val b = gray(donor)
        // Match print within the paper. A stationary tabletop must not anchor alignment.
        val x0 = maxOf(limit, paper.left + paper.width / 8)
        val x1 = minOf(b.cols() - limit, paper.right - paper.width / 8)
        val y0 = paper.top + paper.height / 3
        val y1 = paper.bottom - paper.height / 3
        if (x1 <= x0) return null
        val template = a.submat(y0, y1, x0, x1).keep()
        val search = b.submat(y0 - limit, y1 + limit, x0 - limit, x1 + limit).keep()
        val scores = Mat().keep()
        Imgproc.matchTemplate(search, template, scores, Imgproc.TM_CCOEFF_NORMED)
        val match = Core.minMaxLoc(scores)
        if (match.maxVal < .80) return null
        val dx = match.maxLoc.x.toInt() - limit
        val dy = match.maxLoc.y.toInt() - limit
        if (abs(dx) >= limit || abs(dy) >= limit) return null

        val left = maxOf(0, -dx)
        val right = minOf(w, b.cols() - dx)
        val top = maxOf(0, -dy)
        val bottom = minOf(h, b.rows() - dy)
        val first = a.submat(top, bottom, left, right).keep()
        val second = b.submat(top + dy, bottom + dy, left + dx, right + dx).keep()
        // A translation may leave a narrow strip of the original around the donor.
        // Never let that extra boundary cross a stroke.
        for (mat in listOf(first, second)) {
            fun uniform(strip: Mat): Boolean {
                val range = Core.minMaxLoc(strip.keep())
                return range.maxVal - range.minVal <= 32 && (range.minVal >= 140 || sweep != null)
            }
            if (left > 0 && !uniform(mat.colRange(0, 3))) return null
            if (right < w && !uniform(mat.colRange(mat.cols() - 3, mat.cols()))) return null
            if (top > 0 && !uniform(mat.rowRange(0, 3))) return null
            if (bottom < h && !uniform(mat.rowRange(mat.rows() - 3, mat.rows()))) return null
        }
        val area = if (sweep == null) Paper(left, top, right, bottom) else paper
        if (area.left < left || area.right > right || area.top < top || area.bottom > bottom) return null
        fun print(mat: Mat) = mat.submat(area.top - top, area.bottom - top,
            area.left - left, area.right - left).keep()
        val reference = print(first)
        val candidate = print(second)
        val line = ByteArray(area.width)
        val cuts = focusCuts(area.height, count) { y ->
            reference.get(y, 0, line) == line.size && blankPaper(line) &&
                candidate.get(y, 0, line) == line.size && blankPaper(line)
        } ?: return null
        val replace = BooleanArray(count) { i ->
            (focusWinner(reference, candidate, cuts[i], cuts[i + 1], sigma = 3.0) ?: return null) < 0
        }
        if (replace.none { it }) return null
        pending = base.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(pending)
        for (i in replace.indices) if (replace[i]) {
            val start = if (i == 0) top else area.top + cuts[i]
            val end = if (i == count - 1) bottom else area.top + cuts[i + 1]
            val dest = if (horizontal) Rect(start, left, end, right) else Rect(left, start, right, end)
            val src = Rect(dest).apply { if (horizontal) offset(dy, dx) else offset(dx, dy) }
            canvas.drawBitmap(donor, src, dest, null)
        }
        return pending.also { pending = null }
    } finally {
        mats.forEach { it.release() }
        pending?.recycle()
    }
}
