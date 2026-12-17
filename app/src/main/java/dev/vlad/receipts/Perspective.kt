package dev.vlad.receipts

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Corners are pixel boundaries in TL, TR, BR, BL order. The caller retains the source. */
internal fun warpReceipt(source: Bitmap, warp: ReceiptWarp): Bitmap? {
    if (source.isRecycled) return null
    val width = warp.width
    val height = warp.height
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
        val from = points(warp.corners)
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
