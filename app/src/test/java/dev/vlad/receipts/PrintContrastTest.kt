package dev.vlad.receipts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PrintContrastTest {
    private val width = 64
    private fun gray(value: Int) = 0xff000000.toInt() or (value * 0x010101)

    private fun filtered(source: IntArray): IntArray = source.copyOf().also {
        enhancePrint(it, IntArray(it.size), width, it.size / width, 6)
    }

    @Test fun increasesStrokeContrastByOneQuarterInLightAndShade() {
        val source = IntArray(width * 64) { i ->
            val paper = if (i / width < 32) 240 else 180
            gray(if (i % width in 30..33) paper - 80 else paper)
        }
        val result = filtered(source)
        for (y in listOf(16, 48)) {
            val paper = if (y == 16) 240 else 180
            assertEquals(gray(paper), result[y * width + 29])
            assertEquals(gray(paper - 100), result[y * width + 31])
        }
    }

    @Test fun preservesPaperGradientTableEdgeNoiseAndColour() {
        val source = IntArray(width * 64) { i ->
            val x = i % width
            gray(if (x < 15) 70 else 160 + x)
        }
        source[24 * width + 30] = 0xffad4156.toInt()
        source[40 * width + 30] = gray(185)
        assertArrayEquals(source, filtered(source))
    }

    @Test fun keepsNearBlackDetailsAndSeparatesFaintDots() {
        val source = IntArray(width * 64) { gray(220) }
        val i = 20 * width + 30
        source[i] = gray(200)
        source[i + 2] = gray(12)
        source[i + 4] = gray(0)
        val result = filtered(source)
        assertEquals(gray(195), result[i])
        assertEquals(gray(220), result[i + 1])
        assertEquals(gray(8), result[i + 2])
        assertEquals(gray(0), result[i + 4])
    }
}
