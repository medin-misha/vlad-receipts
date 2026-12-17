package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class AutomaticCropTest {
    private val w = 800
    private val h = 1200
    private val paper = Paper(196, 115, 604, 1085)
    private val mask = Paper(190, 105, 610, 1095)
    private val text = Paper(226, 165, 550, 1040)

    @Test fun woodGrainCanVetoTheContourButConfirmedTextKeepsTheWholeReceipt() {
        val gray = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                x !in paper.left until paper.right || y !in paper.top until paper.bottom ->
                    if (y % 41 < 3) 26 else 96
                x in 226..550 && y in 165..1040 && x % 9 < 3 && y % 24 < 8 -> 42
                else -> 226
            }
        }
        val camera = CameraDetector { _, _, _ -> mask }
        val seen = camera.observe(gray, w, h)
        assertTrue(seen.printed)
        assertEquals(paper, seen.box)
        assertNull(receiptCrop(gray, w, h))
        val outline = CaptureOutline(w, h, seen.box, mask)
        val crop = checkNotNull(outline.confirmedCrop(w, h, text))
        assertEquals(Paper(169, 75, 631, 1125), crop.bounds)
        assertNotNull(outline.copy(mask = null).confirmedCrop(w, h, text))
    }

    @Test fun onlyConfirmedLinesInsideTheMaskCanRecoverAnUncertainContour() {
        val frame = CaptureOutline(w, h, null, mask)
        assertNotNull(frame.confirmedCrop(w, h, text))
        assertNull(frame.confirmedCrop(w, h, null))
        assertNull(frame.confirmedCrop(w, h, text.copy(right = 701)))
        assertNull(frame.confirmedCrop(w, h, text.copy(bottom = 195)))
        assertNull(frame.copy(mask = null).confirmedCrop(w, h, text))
        assertNull(frame.copy(mask = mask.copy(top = 0)).confirmedCrop(w, h, text))
    }

    @Test fun recognitionCoordinatesUndoReductionAndAllTurns() {
        val expected = Paper(300, 150, 2100, 1425)
        assertEquals(expected, Paper(100, 50, 700, 475).unrotate(800, 600, 0, 2400, 1800))
        assertEquals(expected, Paper(125, 100, 550, 700).unrotate(600, 800, 90, 2400, 1800))
        assertEquals(expected, Paper(100, 125, 700, 550).unrotate(800, 600, 180, 2400, 1800))
        assertEquals(expected, Paper(50, 100, 475, 700).unrotate(600, 800, 270, 2400, 1800))
    }
}
