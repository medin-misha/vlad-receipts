package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class SharpnessTest {
    private val width = 720
    private val height = 1200
    private fun image(pixel: (Int, Int) -> Int) = IntArray(width * height) {
        pixel(it % width, it / width)
    }

    private fun ink(x: Int, y: Int) = y % 38 in 1..16 && x % 14 in 0..3 && x in 90..620
    private fun check(image: IntArray) = Sharpness.check(image, width, height)

    @Test fun narrowPaperHasTheSameQualityOnAnyTable() {
        for (background in listOf(12, 65, 125)) {
            val frame = image { x, y ->
                when {
                    x !in 300..419 || y !in 50..1149 -> background
                    x in 310..409 && x % 12 < 4 && y % 38 < 15 -> 38
                    else -> 225
                }
            }
            val seen = ReceiptDetector().observe(frame, width, height)
            val area = requireNotNull(seen.qualityArea(width, height))
            assertEquals(Quality.CLEAR, Sharpness.check(frame, width, height, area))
            if (background == 12) assertEquals(Quality.DARK, check(frame))
            assertEquals(null, seen.copy(printed = false).qualityArea(width, height))
            assertEquals(null, seen.copy(clipped = true).qualityArea(width, height))
        }
    }

    @Test fun sharpBackgroundDoesNotCoverAFeaturelessSheet() {
        val area = ReceiptDetector.Paper(120, 100, 320, 1050)
        val frame = image { x, y ->
            if (x in 120..319 || !ink(x, y)) 220 else 40
        }
        assertEquals(Quality.NO_DETAIL, Sharpness.check(frame, width, height, area))
    }

    @Test fun focusedText() {
        assertEquals(Quality.CLEAR, check(image { x, y -> if (ink(x, y)) 50 else 230 }))
    }

    @Test fun blurredText() {
        val lines = image { x, y -> if (ink(x, y)) 50 else 230 }
        val blurred = image { x, y ->
            if (x < 4 || x >= width - 4 || y < 4 || y >= height - 4) 230
            else {
                var value = 0
                for (i in -4..4) for (j in -4..4) value += lines[(y + j) * width + x + i]
                value / 81
            }
        }
        assertEquals(Quality.BLURRY, check(blurred))
    }

    @Test fun sharpBackgroundCannotRescueBlankCenter() {
        val edges = image { x, y -> if (x < 180 && ink(x, y)) 25 else 190 }
        assertEquals(Quality.BLURRY, check(edges))
    }

    @Test fun sharpNamesAndPricesWithBlankGutter() {
        val columns = image { x, y ->
            if ((x in 100..195 || x in 530..595) && ink(x, y)) 25 else 230
        }
        assertEquals(Quality.CLEAR, check(columns))
    }

    @Test fun sharpOuterColumnsCannotRescueBlurredCentralText() {
        val columns = image { x, y ->
            when {
                (x in 100..195 || x in 530..595) && ink(x, y) -> 25
                x in 220..510 -> 100 + 12 * abs(x % 20 - 10)
                else -> 230
            }
        }
        assertEquals(Quality.BLURRY, check(columns))
    }

    @Test fun emptyOrPoorlyLitFrames() {
        val random = Random(7)
        assertEquals(Quality.NO_DETAIL, check(image { _, _ -> random.nextInt(177, 193) }))
        assertEquals(Quality.DARK, check(image { _, _ -> 45 }))
        assertEquals(Quality.BRIGHT, check(image { _, _ -> 255 }))
        assertEquals(Quality.TOO_SMALL, Sharpness.check(IntArray(360 * 160), 360, 160))
    }
}
