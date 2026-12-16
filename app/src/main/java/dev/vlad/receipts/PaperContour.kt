package dev.vlad.receipts

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Local edges can survive shadows that split the global brightness mask. */
internal object PaperContour {
    private const val MARGIN = 4

    fun find(gray: IntArray, w: Int, h: Int): ReceiptDetector.Paper? {
        if (minOf(w, h) < 70 || gray.size != w * h || !OpenCvRuntime.available) return null
        val image = Mat()
        val hierarchy = Mat()
        val curve = MatOfPoint2f()
        val quad = MatOfPoint2f()
        val contours = ArrayList<MatOfPoint>()
        val kernel = Mat()
        try {
            image.create(h, w, CvType.CV_32SC1)
            image.put(0, 0, gray)
            image.convertTo(image, CvType.CV_8U)
            Imgproc.GaussianBlur(image, image, Size(5.0, 5.0), 0.0)
            Imgproc.Canny(image, image, 12.0, 32.0)
            Imgproc.morphologyEx(image, image, Imgproc.MORPH_CLOSE, kernel, Point(-1.0, -1.0), 2)
            Imgproc.findContours(image, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            var sheet: ReceiptDetector.Paper? = null
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < gray.size * .02) continue
                val r = Imgproc.boundingRect(contour)
                val box = ReceiptDetector.Paper(r.x, r.y, r.x + r.width, r.y + r.height)
                if (box.left < MARGIN || box.top < MARGIN ||
                    box.right > w - MARGIN || box.bottom > h - MARGIN) continue
                val fraction = if (area < gray.size * .10) .60 else .45
                if (maxOf(box.width, box.height) < maxOf(w, h) * fraction) continue

                contour.convertTo(curve, CvType.CV_32F)
                val bounds = Imgproc.minAreaRect(curve).size
                if (minOf(bounds.width, bounds.height) < 16 || area < bounds.area() * .78) continue
                Imgproc.approxPolyDP(curve, quad, maxOf(2.0, minOf(w, h) * .014), true)
                if (quad.total() != 4L) continue
                val signedArea = Imgproc.contourArea(quad, true)
                if (abs(signedArea) !in area * .90..area * 1.10) continue
                val points = quad.toArray()
                val winding = sign(signedArea)
                if (!points.indices.all { brightInside(gray, w, points[it], points[(it + 1) % 4], winding) }) continue
                if (sheet != null) return null // Two convincing sheets are ambiguous.
                sheet = box
            }
            return sheet
        } catch (_: CvException) {
            return null
        } finally {
            contours.forEach { it.release() }
            quad.release()
            curve.release()
            hierarchy.release()
            kernel.release()
            image.release()
        }
    }

    // Sample both sides of each edge, using the winding to point into the sheet.
    private fun brightInside(gray: IntArray, w: Int, a: Point, b: Point, winding: Double): Boolean {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx, dy)
        if (length < 16) return false
        val scale = winding * MARGIN / length
        val offset = (-dy * scale).roundToInt() + (dx * scale).roundToInt() * w
        var matches = 0
        for (i in 2..18) {
            val p = (a.x + dx * i / 20).roundToInt() + (a.y + dy * i / 20).roundToInt() * w
            val paper = gray[p + offset]
            if (paper >= 102 && paper - gray[p - offset] >= 8) matches++
        }
        return matches >= 11
    }
}
