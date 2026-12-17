package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.imgproc.Imgproc

/** Choosing a single AF point on print does not require a multi-shot sweep.
 * The whole-frame text fallback also represents a partial long receipt. */
internal fun Paper.centerFocus(w: Int, h: Int): Boolean =
    width < w && height < h && (compact || width * 2 <= w && height * 2 <= h)

/** Normalized coordinates in the unrotated analysis crop. */
internal data class FocusTarget(val x: Float, val y: Float) {
    fun rotated(degrees: Int): FocusTarget = when (degrees) {
        0 -> this
        90 -> FocusTarget(1f - y, x)
        180 -> FocusTarget(1f - x, 1f - y)
        270 -> FocusTarget(y, 1f - x)
        else -> error("Expected a CameraX rotation")
    }

    companion object {
        fun locate(
            gray: IntArray, w: Int, h: Int, box: Paper,
            avoid: FocusTarget? = null, preferCenter: Boolean = box.centerFocus(w, h),
            qr: QrRegion? = QrRegion.find(gray, w, box)
        ): FocusTarget {
            val center = FocusTarget((box.left + box.right) / (2f * w), (box.top + box.bottom) / (2f * h))
            val short = minOf(box.width, box.height)
            if (short < 8) return center
            // Keep the usual centre target unless it lands on the QR symbol.
            if (avoid == null && preferCenter && qr?.contains((box.left + box.right) / 2,
                    (box.top + box.bottom) / 2) != true) return center
            val dx = maxOf(1, box.width / 12)
            val dy = maxOf(1, box.height / 12)
            val area = Paper(box.left + dx, box.top + dy, box.right - dx, box.bottom - dy)
            val corners = if (OpenCvRuntime.available) cornerMap(gray, w, area) else null
            val side = (short / 5).coerceIn(12, 48)
            // If all the visible strokes were inside the failed metering area, try
            // the opposite half of the paper instead of locking the same spot again.
            var best = when {
                avoid == null -> center
                box.height > box.width -> center.copy(y = center.y +
                    (if (avoid.y >= center.y) -.18f else .18f) * box.height / h)
                else -> center.copy(x = center.x +
                    (if (avoid.x >= center.x) -.18f else .18f) * box.width / w)
            }
            var bestScore = 0f
            for (top in area.top until area.bottom step side) {
                for (left in area.left until area.right step side) {
                    var horizontal = 0
                    var vertical = 0
                    var count = 0
                    var distance = Int.MAX_VALUE
                    var px = 0
                    var py = 0
                    for (y in top until minOf(top + side, area.bottom)) {
                        for (x in left until minOf(left + side, area.right)) {
                            if (qr?.contains(x, y) == true) continue
                            val i = y * w + x
                            val gx = maxOf(gray[i - 1], gray[i + 1]) - gray[i] >= 20
                            val gy = maxOf(gray[i - w], gray[i + w]) - gray[i] >= 20
                            if (gx) horizontal++
                            if (gy) vertical++
                            val corner = corners != null &&
                                corners[(y - area.top) * area.width + x - area.left].toInt() != 0
                            if (!corner && !(gx && gy)) continue
                            count += if (corner) 3 else 1
                            // Meter on a stroke near the cluster's center, even in a two-column layout.
                            val d = abs(x - left - side / 2) + abs(y - top - side / 2)
                            if (d < distance) {
                                distance = d
                                px = x
                                py = y
                            }
                        }
                    }
                    if (count == 0) continue
                    val target = FocusTarget((px + .5f) / w, (py + .5f) / h)
                    if (avoid != null && abs(avoid.x - target.x) < .12f &&
                        abs(avoid.y - target.y) < .12f) continue
                    // Parallel bars have very few edges across their long axis.
                    val balance = minOf(horizontal, vertical).toFloat() / maxOf(1, horizontal, vertical)
                    val offset = abs(px - box.left - box.width / 2).toFloat() / box.width +
                        abs(py - box.top - box.height / 2).toFloat() / box.height
                    val score = count * balance * (1f - .5f * offset)
                    if (score > bestScore) {
                        bestScore = score
                        best = target
                    }
                }
            }
            return best
        }

        private fun cornerMap(gray: IntArray, w: Int, area: Paper): ByteArray? {
            var image: Mat? = null
            var points: MatOfPoint? = null
            try {
                val pixels = ByteArray(area.width * area.height)
                var n = 0
                for (y in area.top until area.bottom) for (x in area.left until area.right) {
                    pixels[n++] = gray[y * w + x].toByte()
                }
                image = Mat(area.height, area.width, CvType.CV_8UC1)
                image.put(0, 0, pixels)
                points = MatOfPoint()
                Imgproc.goodFeaturesToTrack(image, points, 400, .02, 3.0)
                if (points.empty()) return null
                pixels.fill(0)
                for (p in points.toArray()) pixels[p.y.toInt() * area.width + p.x.toInt()] = 1
                return pixels
            } catch (_: CvException) {
                return null
            } catch (_: LinkageError) {
                return null
            } finally {
                points?.release()
                image?.release()
            }
        }
    }
}
