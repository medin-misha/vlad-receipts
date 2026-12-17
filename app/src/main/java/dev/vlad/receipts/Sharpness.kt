package dev.vlad.receipts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal fun IntArray.toLumaInPlace(): IntArray {
    val pixels = this
    for (i in pixels.indices) {
        val rgb = pixels[i]
        pixels[i] = (77 * ((rgb shr 16) and 255) + 150 * ((rgb shr 8) and 255) +
            29 * (rgb and 255)) shr 8
    }
    return pixels
}

// A coarse mask or a focus hint alone cannot exclude parts of the frame.
internal fun ReceiptDetector.Observation.qualityArea(w: Int, h: Int) = box?.takeIf {
    printed && !clipped && it.left > 0 && it.top > 0 && it.right < w && it.bottom < h &&
        min(it.width, it.height) >= 48
}

enum class Quality { CLEAR, BLURRY, DARK, BRIGHT, NO_DETAIL, TOO_SMALL, CLIPPED }

/** Input is 8-bit luminance, with the longer edge scaled to at most 1200 px. */
object Sharpness {
    const val SAMPLE_SIZE = 1200

    fun check(gray: IntArray, width: Int, height: Int): Quality = check(gray, width, height, null)

    internal fun check(
        gray: IntArray, stride: Int, frameHeight: Int, paper: ReceiptDetector.Paper?,
        qr: QrRegion? = QrRegion.find(gray, stride, paper ?: ReceiptDetector.Paper(0, 0, stride, frameHeight))
    ): Quality {
        require(gray.size == stride * frameHeight)
        if (min(stride, frameHeight) < 48 || max(stride, frameHeight) < 480) return Quality.TOO_SMALL
        val width = paper?.width ?: stride
        val height = paper?.height ?: frameHeight
        if (min(width, height) < 48) return Quality.TOO_SMALL
        val left = paper?.left ?: 0
        val top = paper?.top ?: 0

        // Ignore the outer edges of the sheet and require detail in separate regions.
        val columns = (width / 150).coerceIn(2, 6)
        val rows = (height / 150).coerceIn(2, 6)
        // Short tickets may have only a few lines between the code and the paper edge.
        val inset = if (qr != null && paper != null) 20 else 10
        val dx = max(3, width / inset)
        val dy = max(3, height / inset)
        val stepX = (width - 2 * dx) / columns
        val stepY = (height - 2 * dy) / rows
        var light = 0L
        var clipped = 0
        var detailed = 0
        var sharp = 0
        var centerSharp = false
        var centerDetailed = false
        val sharpByRow = IntArray(rows)
        val sharpByColumn = IntArray(columns)
        for (row in 0 until rows) {
            for (col in 0 until columns) {
                val x0 = left + dx + col * stepX
                val y0 = top + dy + row * stepY
                var edges = 0
                var crispEdges = 0
                for (y in y0 until y0 + stepY) {
                    for (x in x0 until x0 + stepX) {
                        val i = y * stride + x
                        light += gray[i]
                        if (gray[i] >= 249) clipped++
                        if (qr?.contains(x, y) == true) continue
                        // Smooth across the edge to suppress high-frequency sensor noise.
                        val gx = abs(gray[i + 1] + gray[i + stride + 1] -
                            gray[i - 1] - gray[i + stride - 1]) / 2
                        val gy = abs(gray[i + stride] + gray[i + stride + 1] -
                            gray[i - stride] - gray[i - stride + 1]) / 2
                        val slope = max(gx, gy)
                        if (slope < 20) continue
                        edges++
                        // A narrow edge changes most of its brightness in two pixels.
                        val wide = if (gx >= gy) abs(gray[i + 3] - gray[i - 3])
                            else abs(gray[i + 3 * stride] - gray[i - 3 * stride])
                        if (slope >= 42 && slope * 10 >= wide * 7) crispEdges++
                    }
                }
                if (edges < stepX * stepY / 100) continue
                detailed++
                val central = col in columns / 3..(columns - 1 - columns / 3) &&
                    row in rows / 3..(rows - 1 - rows / 3)
                if (central) centerDetailed = true
                if (crispEdges * 5 >= edges) {
                    sharp++
                    sharpByRow[row]++
                    sharpByColumn[col]++
                    if (central) centerSharp = true
                }
            }
        }
        val count = rows * columns * stepX * stepY
        // A receipt can have a blank gutter between products and prices. In that case
        // require repeated sharp features in separate columns as well as separate rows.
        val separatedText = !centerDetailed && sharpByRow.count { it >= 2 } >= 2 &&
            sharpByColumn.count { it >= 2 } >= 2
        // Only a verified paper boundary can rule out sharp background around the code.
        val codeAtCenter = paper != null && !centerDetailed && qr?.contains(left + width / 2, top + height / 2) == true
        return when {
            light / count < 60 -> Quality.DARK
            clipped > count * 0.985 -> Quality.BRIGHT
            detailed < 2 -> Quality.NO_DETAIL
            (!centerSharp && !separatedText && !codeAtCenter) || sharp < 2 || sharp * 2 < detailed -> Quality.BLURRY
            else -> Quality.CLEAR
        }
    }
}
