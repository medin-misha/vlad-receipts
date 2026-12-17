package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class LongRollDetectionTest {
    private val width = 480
    private val height = 960
    private val roll = Paper(120, 80, 300, 880)

    // The table is as bright as the paper. Ink alone cannot establish a crop.
    private fun scene(last: Int = 830) = IntArray(width * height) {
        val x = it % width
        val y = it / width
        if (x in 145..280 && x % 8 < 3 && y in 120..last && y % 26 < 10) 38 else 220
    }

    @Test fun fullFramePrintCanStillMeterAllThreeAreasInBothOrientations() {
        val frame = scene()
        val rotated = IntArray(frame.size) { frame[(height - 1 - it % height) * width + it / height] }
        for (vertical in listOf(true, false)) {
            val w = if (vertical) width else height
            val h = if (vertical) height else width
            val gray = if (vertical) frame else rotated
            val hint = if (vertical) roll else Paper(80, 120, 880, 300)
            val detector = CameraDetector { _, _, _ -> hint }
            val seen = detector.observe(gray, w, h)
            assertEquals(Paper(0, 0, w, h), seen.box)
            assertTrue(seen.printed)
            assertEquals(hint, seen.focusArea)
            assertNull(detector.zoomHint)
            val viewport = PreviewViewport(w, h, 0)
            val guide = checkNotNull(viewport.outline(gray, seen))
            assertEquals(4, guide.points.filterNotNull().size)
            assertNull(viewport.outline(gray, seen.copy(printed = false)))
            val shutter = AutoShutter()
            for (now in 0L..600L step 60) {
                if (shutter.update(gray, w, h, seen, now) == AutoShutter.State.CAPTURE) break
                shutter.focus?.result = FocusResult.SUCCESS
            }
            assertNotNull(shutter.captured)
            val sweep = checkNotNull(shutter.focus?.sweep)
            assertEquals(3, sweep.targets.size)
            val positions = sweep.targets.map { if (vertical) it.y * h else it.x * w }
            assertTrue(positions[0] in 80f..346f)
            assertTrue(positions[1] in 347f..613f)
            assertTrue(positions[2] in 614f..880f)
            assertEquals(roll, sweep.paper(width, height))
            assertTrue(sweep.targets.all {
                it.x * w in hint.left.toFloat()..hint.right.toFloat() &&
                    it.y * h in hint.top.toFloat()..hint.bottom.toFloat()
            })
        }
    }

    @Test fun aMaskAloneOrInkAtJustOneEndCannotInventALongReceipt() {
        val detector = CameraDetector { _, _, _ -> roll }
        for (frame in listOf(scene(150), scene(0))) {
            assertNull(detector.observe(frame, width, height).focusArea)
        }
        assertFalse(detector.observe(scene(0), width, height).printed)
        val clipped = CameraDetector { _, _, _ -> roll.copy(top = 0) }
        assertNull(clipped.observe(scene(), width, height).focusArea)
    }

    @Test fun maskArrivingAfterFirstFocusCanStartTheSweep() {
        val gray = scene()
        val shutter = AutoShutter()
        val full = ReceiptDetector().observe(gray, width, height)
        shutter.update(gray, width, height, full, 0)
        shutter.update(gray, width, height, full, 60)
        assertNull(shutter.focus?.sweep)
        val seen = full.copy(focusArea = roll)
        shutter.update(gray, width, height, seen, 120)
        assertEquals(3, shutter.focus?.sweep?.targets?.size)
        shutter.focus!!.result = FocusResult.FAILED
        shutter.update(gray, width, height, seen, 180)
        shutter.focus!!.result = FocusResult.FAILED
        shutter.update(gray, width, height, seen, 240)
        assertEquals(FocusPass.CONTINUOUS, shutter.focus?.pass)
        assertEquals(3, shutter.focus?.sweep?.targets?.size)
    }
}
