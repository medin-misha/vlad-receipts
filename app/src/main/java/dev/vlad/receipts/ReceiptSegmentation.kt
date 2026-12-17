package dev.vlad.receipts

import android.util.Log
import dev.vlad.receipts.ReceiptDetector.Paper
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net

/** One CPU network shared by preview and JPEG workers. Net.setInput/forward are stateful. */
internal object ReceiptSegmentation {
    private const val SIDE = 160
    private val input = FloatArray(SIDE * SIDE)
    private val output = FloatArray(MASK_SIDE * MASK_SIDE)
    private val mask = ReceiptMask()
    private var network: Net? = null
    private var unavailable = false

    private fun load(): Net {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/dev/vlad/receipts/receipt.onnx"))
            .use { it.readBytes() }
        val model = MatOfByte()
        try {
            model.fromArray(*bytes)
            return Dnn.readNetFromONNX(model)
        } finally {
            model.release()
        }
    }

    @Synchronized
    fun find(gray: IntArray, w: Int, h: Int): Paper? {
        if (unavailable || !OpenCvRuntime.available || minOf(w, h) < SIDE) return null
        try {
            val net = network ?: load().also { network = it }
            // Average each cell before shrinking. Point samples can lose all the fine print.
            var p = 0
            for (row in 0 until SIDE) {
                val top = row * h / SIDE
                val bottom = (row + 1) * h / SIDE
                for (col in 0 until SIDE) {
                    val left = col * w / SIDE
                    val right = (col + 1) * w / SIDE
                    var sum = 0
                    for (y in top until bottom) {
                        val base = y * w
                        for (x in left until right) sum += gray[base + x]
                    }
                    input[p++] = sum / (127.5f * (bottom - top) * (right - left)) - 1f
                }
            }
            val blob = Mat(intArrayOf(1, 1, SIDE, SIDE), CvType.CV_32F)
            val origin = IntArray(4)
            try {
                blob.put(origin, input)
                net.setInput(blob)
                val result = net.forward()
                try {
                    check(result.dims() == 4 && result.total() == output.size.toLong())
                    check(result.get(origin, output) == output.size * Float.SIZE_BYTES)
                } finally {
                    result.release()
                }
            } finally {
                blob.release()
            }
            return mask.bounds(output, w, h)
        } catch (error: LinkageError) {
            disable(error)
        } catch (error: Exception) {
            disable(error)
        }
        return null
    }

    private fun disable(error: Throwable) {
        unavailable = true
        network = null
        Log.w("ReceiptSegmentation", "Using contour detection for this session", error)
    }
}

internal const val MASK_SIDE = 80

/** Consumes a probability map in unrotated sensor coordinates. */
internal class ReceiptMask {
    private val queue = IntArray(MASK_SIDE * MASK_SIDE)

    fun bounds(prob: FloatArray, w: Int, h: Int): Paper? {
        val n = MASK_SIDE
        var largest = 0
        var best: Paper? = null
        for (start in prob.indices) {
            if (prob[start] < .5f) continue
            var count = 0
            var confidence = 0.0
            fun visit(i: Int) {
                if (prob[i] >= .5f) {
                    queue[count++] = i
                    confidence += prob[i]
                    prob[i] = 0f
                }
            }
            visit(start)
            var x0 = n
            var y0 = n
            var x1 = 0
            var y1 = 0
            var head = 0
            while (head < count) {
                val i = queue[head++]
                val x = i % n
                val y = i / n
                x0 = minOf(x0, x)
                y0 = minOf(y0, y)
                x1 = maxOf(x1, x + 1)
                y1 = maxOf(y1, y + 1)
                if (x > 0) visit(i - 1)
                if (x + 1 < n) visit(i + 1)
                if (y > 0) visit(i - n)
                if (y + 1 < n) visit(i + n)
            }
            if (count < 16 || count <= largest || (confidence / count).toFloat() < .70f) continue
            largest = count
            // Never zoom toward a fragment when the dominant sheet crosses the frame.
            best = if (x0 == 0 || y0 == 0 || x1 == n || y1 == n ||
                minOf(x1 - x0, y1 - y0) < 3 || count < (x1 - x0) * (y1 - y0) * .45f) null
            else Paper(x0 * w / n, y0 * h / n, (x1 * w + n - 1) / n, (y1 * h + n - 1) / n)
        }
        return best
    }
}
