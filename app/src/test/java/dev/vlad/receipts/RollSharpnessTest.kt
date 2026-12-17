package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class RollSharpnessTest {
    private val w = 480
    private val h = 1080
    private val box = Paper(110, 80, 310, 980)

    private fun page() = IntArray(w * h) {
        val x = it % w
        val y = it / w
        when {
            x !in box.left until box.right || y !in box.top until box.bottom -> 90 + x % 35
            x % 9 < 3 && y % 19 < 8 -> 42
            else -> 228
        }
    }

    private fun change(rows: IntRange, pixel: (IntArray, Int) -> Int): IntArray {
        val input = page()
        val output = input.copyOf()
        for (y in rows) for (x in box.left until box.right) {
            val i = y * w + x
            output[i] = pixel(input, i)
        }
        return output
    }

    private fun blurred(rows: IntRange) = change(rows) { input, i ->
        var sum = 0
        for (dy in -2..2) for (dx in -2..2) sum += input[i + dy * w + dx]
        sum / 25
    }

    @Test fun onlyConfirmedDetailAcrossTheEntireRollCanSkipASecondExposure() {
        assertEquals(RollDetail.SHARP, rollDetail(page(), w, h, box))
        assertEquals(RollDetail.SOFT_END, rollDetail(blurred(805..979), w, h, box))
        for (frame in listOf(change(80..254) { _, _ -> 228 }, blurred(80..979),
            blurred(125..169), change(805..979) { _, i -> if (i % 8 < 3) 34 else 228 })) {
            assertEquals(RollDetail.INCONCLUSIVE, rollDetail(frame, w, h, box))
        }
    }

    @Test fun clearMiddleCannotHideEitherEndInAnyOrientation() {
        for (rows in listOf(80..254, 805..979)) {
            var frame = blurred(rows)
            assertEquals(Quality.CLEAR, Sharpness.check(frame, w, h))
            var sweep = checkNotNull(FocusSweep.plan(frame, w, h, box))
            repeat(4) {
                val width = if (sweep.horizontal) h else w
                val height = if (sweep.horizontal) w else h
                assertTrue(blurryRollEnd(frame, width, height, sweep.imagePaper(width, height)))
                frame = IntArray(frame.size) { frame[(height - 1 - it % height) * width + it / height] }
                sweep = sweep.rotated(90)
            }
        }
    }

    @Test fun fineCentralRasterDoesNotMakeCrispLighterHeaderLookOutOfFocus() {
        val frame = change(80..979) { _, i ->
            val x = i % w
            val y = i / w
            if (y < 310) {
                if (x % 10 < 4 && y % 20 < 9) 140 else 220
            } else {
                if (x % 4 == 0 && y % 6 < 3) 36 else 230
            }
        }
        assertFalse(blurryRollEnd(frame, w, h, box))
        assertTrue(blurryRollEnd(blurred(80..309), w, h, box))
    }

    @Test fun blankMarginBarcodeOrFaintButCrispPrintDoNotForceARetry() {
        val header = 80..304
        for (frame in listOf(page(), change(header) { _, _ -> 228 },
            change(header) { _, i -> if ((i % w) % 8 < 3) 34 else 228 },
            change(header) { input, i -> if (input[i] < 100) 175 else 228 },
            blurred(125..169))) {
            assertFalse(blurryRollEnd(frame, w, h, box))
        }
    }

    @Test fun requirePrintedReferenceAndFullyVisibleLongRoll() {
        val frame = blurred(80..254)
        assertFalse(blurryRollEnd(frame, w, h, Paper(0, 0, w, h)))
        assertFalse(blurryRollEnd(frame, w, h, box.copy(bottom = 400)))
        frame.fill(228, 300 * w, 770 * w)
        assertFalse(blurryRollEnd(frame, w, h, box))
    }
}
