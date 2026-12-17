package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/** Keep the best original intact until the composite itself passes the normal checks. */
internal fun adaptiveStack(best: Scan, others: List<ByteBuffer>, decode: (ByteBuffer) -> Scan): Scan {
    var composite: Bitmap? = null
    try {
        for (bytes in others) {
            val donor = decode(bytes.duplicate())
            try {
                if (!donor.rectified) continue
                val improved = sharperBands(composite ?: best.image, donor.image) ?: continue
                composite?.recycle()
                composite = improved
            } finally {
                donor.release()
            }
        }
        val image = composite ?: return best
        val merged = automaticScan(image, crop = false, retainAnalysis = true)
        composite = null
        if (merged.quality == Quality.CLEAR && merged.score > 0 &&
            (best.quality != Quality.CLEAR || merged.score >= best.score)) {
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

/** Rectification removes perspective. Only permit a small residual integer translation. */
internal fun sharperBands(base: Bitmap, donor: Bitmap): Bitmap? {
    val w = base.width
    val h = base.height
    val limit = minOf(20, w / 40, h / 80)
    if (w < 160 || h < 720 || h < w ||
        abs(w - donor.width) > limit || abs(h - donor.height) > limit) return null
    val mats = ArrayList<Mat>()
    fun Mat.keep() = apply { mats.add(this) }
    fun gray(bitmap: Bitmap) = Mat().keep().apply {
        Utils.bitmapToMat(bitmap, this)
        Imgproc.cvtColor(this, this, Imgproc.COLOR_RGBA2GRAY)
    }
    var pending: Bitmap? = null
    try {
        val a = gray(base)
        val b = gray(donor)
        val template = a.submat(h / 3, 2 * h / 3, w / 8, 7 * w / 8).keep()
        val search = b.submat(h / 3 - limit, 2 * h / 3 + limit,
            w / 8 - limit, 7 * w / 8 + limit).keep()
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
            fun paper(strip: Mat): Boolean {
                val range = Core.minMaxLoc(strip.keep())
                return range.minVal >= 140 && range.maxVal - range.minVal <= 32
            }
            if (left > 0 && !paper(mat.colRange(0, 3))) return null
            if (right < w && !paper(mat.colRange(mat.cols() - 3, mat.cols()))) return null
            if (top > 0 && !paper(mat.rowRange(0, 3))) return null
            if (bottom < h && !paper(mat.rowRange(mat.rows() - 3, mat.rows()))) return null
        }
        val line = ByteArray(first.cols())
        val height = first.rows()
        fun gap(center: Int) = focusGap(height, center) { y ->
            first.get(y, 0, line) == line.size && blankPaper(line) &&
                second.get(y, 0, line) == line.size && blankPaper(line)
        }
        val cuts = intArrayOf(0, gap(height / 3) ?: return null,
            gap(2 * height / 3) ?: return null, height)
        val replace = BooleanArray(3) { i ->
            (focusWinner(first, second, cuts[i], cuts[i + 1], sigma = 3.0) ?: return null) < 0
        }
        if (replace.none { it }) return null
        pending = base.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(pending)
        for (i in replace.indices) if (replace[i]) {
            val dest = Rect(left, top + cuts[i], right, top + cuts[i + 1])
            val src = Rect(dest).apply { offset(dx, dy) }
            canvas.drawBitmap(donor, src, dest, null)
        }
        return pending.also { pending = null }
    } finally {
        mats.forEach { it.release() }
        pending?.recycle()
    }
}
