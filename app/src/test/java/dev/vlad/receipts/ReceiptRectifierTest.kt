package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ReceiptRectifierTest {
    private fun roll(paperWidth: Int, background: Int, curl: Int = 0): ReceiptRectifier.Result {
        val w = 900
        val h = 1200
        val frame = IntArray(w * h) {
            val x = it % w - (w - paperWidth) / 2
            val y = it / w
            val edge = (curl * kotlin.math.sin(y * .024)).toInt()
            val value = when {
                y !in 90..1109 || x !in edge until paperWidth -> background
                x in paperWidth / 6 until paperWidth * 5 / 6 &&
                    y in 125..1075 && y % 32 < 12 && x % 9 < 3 -> 32
                else -> 232
            }
            0xff000000.toInt() or (value * 0x010101)
        }
        return requireNotNull(ReceiptRectifier.correct(frame, w, h))
    }

    @Test fun weakContrastLongRollStaysSharpAfterCropping() {
        val result = roll(paperWidth = 94, background = 226)
        assertTrue(result.height > 10 * result.width)
        assertFalse(result.padded)
        assertEquals(Quality.CLEAR, result.quality)
    }

    @Test fun curvedEdgeKeepsWholeReceiptWithAnOutsideMargin() {
        val result = roll(paperWidth = 480, background = 65, curl = 20)
        assertTrue(result.padded)
        assertTrue(result.width > 500 && result.height > 1020)
        assertEquals(Quality.CLEAR, result.quality)
    }

    @Test fun straightCropPreservesPixelsAndColorChannels() {
        val frame = IntArray(91 * 135) { (it * 12791) or 0xff000000.toInt() }
        val points = floatArrayOf(10f, 18f, 70f, 18f, 70f, 118f, 10f, 118f)
        val output = requireNotNull(ReceiptRectifier.rectify(frame, 91, 135, points))
        assertEquals(60, output.width)
        assertEquals(100, output.height)
        for (i in output.pixels.indices) {
            assertEquals(frame[(18 + i / 60) * 91 + 10 + i % 60], output.pixels[i])
        }
    }

    @Test fun angledReceiptProducesLevelLinesAndRemovesTheTable() {
        val w = 1200
        val h = 1600
        // Known sloping parallelogram of scanlines; the paper widens from 480 to 640 px.
        val frame = IntArray(w * h) {
            val x = it % w + .5
            val y = it / w + .5
            val f = (y - 200 - .1 * (x - 360)) / 1120
            val u = (x - 360 + 100 * f) / (480 + 160 * f)
            val v = f * 640 / (480 + 160 * f)
            when {
                u !in 0.0..1.0 || v !in 0.0..1.0 -> 0xff303030.toInt()
                v in .147..0.153 || v in .847..0.853 -> 0xff161616.toInt()
                u in .1..0.9 && (u * 40) % 1 < .25 &&
                    v in .23..0.77 && (v * 32) % 1 < .4 -> 0xff262626.toInt()
                else -> 0xffeeeeee.toInt()
            }
        }
        val output = requireNotNull(ReceiptRectifier.correct(frame, w, h))
        assertEquals(Quality.CLEAR, output.quality)
        assertTrue(output.height > output.width)
        fun pixel(x: Double, y: Double) = output.pixels[(output.height * y).toInt() *
            output.width + (output.width * x).toInt()] and 255
        for (x in listOf(.02, .25, .5, .75, .98)) {
            for (y in listOf(.15, .85)) assertTrue(pixel(x, y) < 70)
            for (y in listOf(.01, .1, .9, .99)) assertTrue(pixel(x, y) > 210)
        }
    }

    @Test fun invalidShapesCannotBePublishedAsCorrectedReceipts() {
        val frame = IntArray(400 * 600) { 0xffe1e1e1.toInt() }
        assertNull(ReceiptRectifier.correct(frame, 400, 600))
        assertNull(ReceiptRectifier.rectify(frame, 400, 600, FloatArray(8)))
        assertNull(ReceiptRectifier.rectify(frame, 400, 600,
            floatArrayOf(10f, 20f, 105f, 28f, 115f, 650f, 12f, 580f)))
    }
}
