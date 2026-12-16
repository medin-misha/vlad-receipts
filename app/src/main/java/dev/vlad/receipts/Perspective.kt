package dev.vlad.receipts

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Corners are pixel boundaries in TL, TR, BR, BL order. The caller retains the source. */
internal fun warpReceipt(source: Bitmap, corners: FloatArray): Bitmap? {
    if (source.isRecycled) return null
    val (width, height) = warpSize(source.width, source.height, corners) ?: return null
    val mats = ArrayList<Mat>(4)
    fun Mat.keep() = apply { mats.add(this) }
    // OpenCV puts the origin at the first pixel centre, in both coordinate systems.
    fun points(bounds: FloatArray) = Mat(4, 1, CvType.CV_32FC2).keep().apply {
        put(0, 0, FloatArray(8) { bounds[it] - .5f })
    }

    var pending: Bitmap? = null
    try {
        val w = width.toFloat()
        val h = height.toFloat()
        val from = points(corners)
        val to = points(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h))
        val transform = Imgproc.getPerspectiveTransform(from, to).keep()
        val warped = Mat().keep()
        val rgba = Mat()
        try {
            Utils.bitmapToMat(source, rgba)
            Imgproc.warpPerspective(rgba, warped, transform, Size(width.toDouble(), height.toDouble()),
                Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        } finally {
            rgba.release()
        }
        pending = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(warped, pending)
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

private fun warpSize(width: Int, height: Int, corners: FloatArray): Pair<Int, Int>? {
    if (corners.size != 8) return null
    val p = DoubleArray(8) { corners[it].toDouble() }
    for (i in p.indices step 2) {
        if (p[i] !in 0.0..width.toDouble() || p[i + 1] !in 0.0..height.toDouble()) return null
        // Every turn must be clockwise in image coordinates, including the last one.
        val j = (i + 2) % 8
        val k = (i + 4) % 8
        val cross = (p[j] - p[i]) * (p[k + 1] - p[j + 1]) - (p[j + 1] - p[i + 1]) * (p[k] - p[j])
        if (cross <= 1e-6) return null
    }
    fun edge(i: Int, j: Int) = hypot(p[i] - p[j], p[i + 1] - p[j + 1])
    val top = edge(0, 2)
    val bottom = edge(6, 4)
    val left = edge(0, 6)
    val right = edge(2, 4)
    if (minOf(top, bottom, left, right) < 16) return null

    // Match ReceiptRectifier's proportions and longest edge within the capture memory budget.
    val w = sqrt(top * bottom)
    val h = sqrt(left * right)
    val pixels = width.toLong() * height
    val longest = maxOf(top, bottom, left, right).coerceAtMost(4096.0)
    val scale = minOf(longest / maxOf(w, h), sqrt(pixels / (w * h)))
    val outW = (w * scale).roundToInt()
    val outH = (h * scale).roundToInt()
    if (outW * outH > pixels) return (w * scale).toInt() to (h * scale).toInt()
    return outW to outH
}
