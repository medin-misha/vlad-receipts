package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class PreviewSampleTest {
    private val w = 241
    private val h = 321
    private val box = Paper(28, 20, 212, 298)

    private fun receipt(column: Int = 48, skipRow: Boolean = false) = IntArray(w * h) {
        val x = it % w
        val y = it / w
        when {
            x !in box.left until box.right || y !in box.top until box.bottom -> 64
            skipRow && y in 168..175 -> 207
            x in column..column + 66 && y in 55..266 && x % 9 < 4 && y % 21 < 8 -> 42
            else -> 207
        }
    }

    @Test fun oneAddedOrMissingLineIsEnoughForAnotherCheck() {
        val full = receipt()
        val shorter = receipt(skipRow = true)
        val saved = PreviewSample(full, w, box)
        assertFalse(saved.unchanged(shorter, w, box))
        assertFalse(PreviewSample(shorter, w, box).unchanged(full, w, box))
        assertFalse(saved.unchanged(receipt(122), w, box))
        assertTrue(saved.unchanged(full, w, box))
    }

    @Test fun contrastNoiseAndShadowsOnTheTableDoNotRearm() {
        val image = receipt()
        val saved = PreviewSample(image, w, box)
        val brighter = IntArray(image.size) { image[it] + 42 }
        val noisy = IntArray(image.size) { image[it] + (it % 21) - 10 }
        val background = IntArray(image.size) { if (image[it] == 64) it % 250 else image[it] }
        val faded = IntArray(image.size) { if (image[it] == 42) 197 else image[it] }
        for (frame in listOf(brighter, noisy, background, faded)) {
            assertTrue(saved.unchanged(frame, w, box))
            assertFalse(saved.changedPrint(frame, w, box))
        }
    }

    @Test fun contourMovementCanDisambiguateRepeatedRowsButOneWavingEdgeCannot() {
        val image = receipt()
        val saved = PreviewSample(image, w, box)
        assertTrue(saved.unchanged(image, w, box.copy(top = 12)))
        assertFalse(saved.unchanged(image, w, box.copy(top = 12, bottom = 290)))
        assertTrue(saved.unchanged(image, w, Paper(0, 0, w, h)))
    }

    @Test fun oneChangedDigitOnALargeSheetCanRearmButScatteredNoiseCannot() {
        val width = 720
        val area = Paper(120, 50, 600, 1150)
        val original = IntArray(width * 1200) {
            val x = it % width
            val y = it / width
            if (x in 140..370 && x % 10 < 3 && y % 30 < 12 ||
                x in 557..559 && y in 1080..1095) 38 else 225
        }
        // Replace a 1 by a 7 near the bottom of the sheet.
        val next = original.clone()
        for (y in 1080..1082) for (x in 550..556) next[y * width + x] = 38
        val saved = PreviewSample(original, width, area)
        assertFalse(saved.unchanged(next, width, area))
        assertFalse(PreviewSample(next, width, area).unchanged(original, width, area))
        val noisy = original.clone()
        for (y in 200..800 step 40) noisy[y * width + 520] = 38
        assertTrue(saved.unchanged(noisy, width, area))
        assertTrue(saved.unchanged(IntArray(original.size) { 225 }, width, area))
    }

    @Test fun alignedThinFaintStrokesCannotHideBetweenSamples() {
        val width = 360
        val roll = Paper(164, 35, 196, 445)
        fun printed(column: Int) = IntArray(width * 480) {
            val x = it % width
            val y = it / width
            if (x in 167..192 && y in 40..439 && x % 4 == column && y % 15 < 5) 180 else 215
        }
        val original = printed(1)
        val sample = PreviewSample(original, width, roll)
        assertTrue(sample.unchanged(original, width, roll))
        assertFalse(sample.unchanged(printed(2), width, roll))
    }
}
