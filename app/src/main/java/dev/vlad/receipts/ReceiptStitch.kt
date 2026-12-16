package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Неподвижная камера, бумага движется вверх. Оба исходника остаются у вызывающего. */
internal fun stitchReceipt(first: Bitmap, second: Bitmap): Bitmap? {
    if (first === second || first.isRecycled || second.isRecycled) return null
    val w = first.width
    if (w != second.width || !OpenCvRuntime.available) return null
    val available = Runtime.getRuntime().maxMemory() / 2 - first.allocationByteCount - second.allocationByteCount
    val limit = minOf(8000L, available / (4L * w))
    if (first.height + second.height / 2L > limit) return null

    var pending: Bitmap? = null
    try {
        val (dx, overlap, cut) = locateJoin(first, second) ?: return null
        val seam = first.height - overlap + cut
        val height = first.height - overlap + second.height
        if (height > limit) return null
        pending = createBitmap(w, height)
        val canvas = Canvas(pending)
        canvas.drawColor(Color.WHITE)
        val upper = Rect(0, 0, w, seam)
        canvas.drawBitmap(first, upper, upper, null)
        canvas.drawBitmap(second, Rect(0, cut, w, second.height), Rect(dx, seam, w + dx, height), null)
        return pending.also { pending = null }
    } catch (_: RuntimeException) {
        return null
    } catch (_: LinkageError) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        pending?.recycle()
    }
}

private data class Join(val dx: Int, val overlap: Int, val cut: Int)

private fun locateJoin(first: Bitmap, second: Bitmap): Join? {
    val ratio = minOf(1.0, 720.0 / maxOf(second.width, second.height), 1600.0 / first.height)
    val w = (second.width * ratio).roundToInt()
    val h = (second.height * ratio).roundToInt()
    if (w < 80 || h < 120 || first.height < second.height * .26) return null
    val mats = ArrayList<Mat>()
    fun Mat.keep() = apply { mats.add(this) }
    fun Bitmap.ink(): Mat {
        val gray = Mat().keep()
        val small = scale(w, (height * ratio).roundToInt())
        try {
            Utils.bitmapToMat(small, gray)
        } finally {
            if (small !== this) small.recycle()
        }
        Imgproc.cvtColor(gray, gray, Imgproc.COLOR_RGBA2GRAY)
        // Оставляем тёмные штрихи, убираем плавные перепады освещения.
        Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), .8)
        val paper = Mat().keep()
        Imgproc.GaussianBlur(gray, paper, Size(15.0, 15.0), 0.0)
        Core.subtract(paper, gray, gray)
        return gray
    }
    try {
        val a = first.ink()
        val b = second.ink()
        val margin = w / 10
        val shift = w / 20
        // Ищем по всей длине, чтобы повторный снимок не выдать за продолжение.
        val search = a.colRange(margin, w - margin).keep()
        val scores = Mat().keep()
        fun band(top: Int, bottom: Int): Pair<Int, Int>? {
            val inset = margin + shift
            val strip = b.submat(top, bottom, inset, w - inset).keep()
            val edges = directionalEdges(strip)
            if (minOf(edges.x, edges.y) < 14) return null
            Imgproc.matchTemplate(search, strip, scores, Imgproc.TM_CCOEFF_NORMED)
            val values = FloatArray(scores.total().toInt())
            scores.get(0, 0, values)
            val (x, y) = stitchPeak(values, scores.cols()) ?: return null
            return x - shift to a.rows() - y + top
        }
        val (x1, y1) = band(h * 3 / 100, h * 12 / 100) ?: return null
        val (x2, y2) = band(h * 15 / 100, h * 24 / 100) ?: return null
        if (abs(x1 - x2) > 2 || abs(y1 - y2) > 2) return null
        val overlap = (y1 + y2) / 2.0
        if (overlap !in h * .26..h * .46) return null

        // Предпочитаем просвет между строками в проверенной области.
        val rows = Mat().keep()
        Core.reduce(b, rows, 1, Core.REDUCE_AVG, CvType.CV_32F)
        val ink = FloatArray(h)
        rows.get(0, 0, ink)
        val cut = (h / 10..h / 5).minBy { ink[it - 1] + ink[it] + ink[it + 1] }
        val dy = second.height.toDouble() / h
        return Join(((x1 + x2) * .5 * second.width / w).roundToInt(),
            (overlap * dy).roundToInt(), (cut * dy).roundToInt())
    } finally {
        mats.forEach { it.release() }
    }
}

/** Соседние пиксели одного пика допустимы, ещё одна похожая строка чека — нет. */
internal fun stitchPeak(scores: FloatArray, columns: Int): Pair<Int, Int>? {
    val best = scores.indices.maxByOrNull { scores[it] } ?: return null
    if (!scores[best].isFinite() || scores[best] < .65f) return null
    val x = best % columns
    val y = best / columns
    for (i in scores.indices) {
        if (scores[i] >= scores[best] - .08f &&
            (abs(i % columns - x) > 3 || abs(i / columns - y) > 3)) return null
    }
    return x to y
}
