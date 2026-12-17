package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Observation
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class AutoZoomTest {
    private val small = Observation(Paper(160, 200, 200, 280), true, true)
    private val empty = Observation(null, false, false)
    private val table = IntArray(360 * 480) { 72 }
    private val zoom = AutoZoom(1f, 8f)

    private fun AutoZoom.frame(now: Long, seen: Observation = small) =
        update(seen, table, 360, 480, now) { null }

    @Test fun missingReceiptTriggersTwoSearchStepsThenWaitsForANewScene() {
        val search = ZoomSearch()
        val wide = AutoZoom(1f, 4f, search)
        for (now in 0L..1_100L step 100) assertNull(wide.frame(now, empty))
        assertEquals(1.5f, wide.frame(1_200, empty))

        // CameraX restarts the analyzer after every acknowledged command.
        val first = AutoZoom(1.5f, 4f, search)
        for (now in 1_300L..2_200L step 100) assertNull(first.frame(now, empty))
        assertEquals(2f, first.frame(2_300, empty))
        val second = AutoZoom(2f, 4f, search)
        for (now in 2_400L..3_300L step 100) assertNull(second.frame(now, empty))
        assertEquals(1f, second.frame(3_400, empty))

        val restored = AutoZoom(1f, 4f, search)
        for (now in 3_500L..12_000L step 100) assertNull(restored.frame(now, empty))
        for (y in 200..279) for (x in 160..199) table[y * 360 + x] = 210
        val retry = (12_100L..13_200L step 100).firstNotNullOfOrNull { restored.frame(it, empty) }
        assertEquals(1.5f, retry)
    }

    @Test fun textWithoutEdgesInASearchCropCannotTriggerAnAutomaticShot() {
        val search = ZoomSearch()
        val wide = AutoZoom(1f, 4f, search)
        for (now in 0L..1_200L step 100) wide.frame(now, empty)
        val closer = AutoZoom(1.5f, 4f, search)
        val text = IntArray(table.size) {
            if (it % 360 % 7 < 2 && it / 360 % 16 < 5) 42 else 210
        }
        val full = ReceiptDetector().observe(text, 360, 480)
        assertTrue(full.printed)
        assertEquals(Paper(0, 0, 360, 480), full.box)
        val shutter = AutoShutter()
        for (now in 1_300L..2_200L step 100) {
            assertNull(closer.update(full, text, 360, 480, now) { null })
            val seen = closer.forCapture(full)
            assertFalse(seen.printed)
            assertNotEquals(AutoShutter.State.CAPTURE, shutter.update(text, 360, 480, seen, now))
            shutter.focus?.result = FocusResult.SUCCESS
        }
        assertEquals(1f, closer.frame(2_300, full))
        assertSame(full, wide.forCapture(full))
    }

    @Test fun edgeWarningCanTriggerASearchButCannotKeepZoomingIntoACutSheet() {
        val cut = Observation(null, false, true, clipped = true)
        val search = ZoomSearch()
        val wide = AutoZoom(1f, 4f, search)
        for (now in 0L..1_100L step 100) assertNull(wide.frame(now, cut))
        assertEquals(1.5f, wide.frame(1_200, cut))
        val closer = AutoZoom(1.5f, 4f, search)
        val full = small.copy(box = Paper(0, 0, 360, 480))
        for (now in 1_300L..2_200L step 100) {
            assertNull(closer.frame(now, if (now == 1_600L) full else cut))
            assertTrue(closer.searching)
        }
        assertEquals(1f, closer.frame(2_300, cut))
    }

    @Test fun searchHoldsAFullyDetectedReceiptAndRespectsZoomLimits() {
        val search = ZoomSearch()
        val wide = AutoZoom(1f, 1.3f, search)
        for (now in 0L..1_100L step 100) assertNull(wide.frame(now, empty))
        assertEquals(1.3f, wide.frame(1_200, empty))
        val closer = AutoZoom(1.3f, 1.3f, search)
        assertNull(closer.frame(1_300, empty))
        for (now in 1_400L..3_400L step 100) {
            assertNull(closer.frame(now))
            assertFalse(closer.searching)
        }
        for (now in 3_500L..4_100L step 100) assertNull(closer.frame(now, empty))
        assertEquals(1f, closer.frame(4_200, empty))
    }

    @Test fun normalPrintOrAnInterruptionRestartsTheMissingReceiptTimer() {
        val normal = small.copy(box = Paper(60, 55, 300, 425))
        for (now in 0L..1_100L step 100) assertNull(zoom.frame(now, empty))
        assertNull(zoom.frame(1_200, normal))
        for (now in 1_300L..2_400L step 100) assertNull(zoom.frame(now, empty))
        for (now in 3_000L..4_100L step 100) assertNull(zoom.frame(now, empty))
        assertEquals(1.5f, zoom.frame(4_200, empty))
        val fixed = AutoZoom(1f, 1f)
        for (now in 0L..3_000L step 100) assertNull(fixed.frame(now, empty))
    }

    @Test fun lightOnWoodReachingTheRimDoesNotVetoZoomInEitherOrientation() {
        val w = 591
        val h = 1280
        // A small printed slip on grainy wood. Only the pool of light
        // touches the right edge, unless the paper itself is moved there.
        fun scene(left: Int, extraPrint: Boolean = false, wood: Int = 120): IntArray {
            val random = java.util.Random(42)
            return IntArray(w * h) {
                val x = it % w
                val y = it / w
                val paper = x in left until left + 192 && y in 446 until 768
                val light = when {
                    paper && x - left in 17..172 && y in 476..736 && x % 9 < 3 && y % 19 < 7 -> 73.0
                    paper -> 198.0
                    extraPrint && x in 415..500 && y in 500..730 && x % 9 < 3 && y % 19 < 7 -> 30.0
                    x >= 90 && y in 187..979 -> wood + 9 * kotlin.math.sin(y * .9) +
                        6 * kotlin.math.sin(x * .05 + y * .2)
                    else -> 60.0
                }
                (light + random.nextGaussian() * (if (paper) 3 else 9)).toInt().coerceIn(0, 255)
            }
        }
        val detector = ReceiptDetector()
        val frame = scene(198)
        val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
        for ((gray, width) in listOf(frame to w, rotated to h, scene(198, wood = 156) to w)) {
            val height = gray.size / width
            val seen = detector.observe(gray, width, height)
            assertTrue(seen.printed)
            assertFalse(seen.clipped)
            assertNull(detector.clippedSheet)
            val box = requireNotNull(seen.box)
            assertNotNull(ReceiptCorners.find(gray, width, height, box))
            val camera = AutoZoom(1f, 5f)
            fun update(now: Long) = camera.update(seen, gray, width, height, now) { null }
            assertNull(update(0))
            assertNull(update(90))
            assertEquals(2.2f, update(180)!!, .06f)
        }
        for (invalid in listOf(scene(425), scene(198, extraPrint = true))) {
            val seen = detector.observe(invalid, w, h)
            assertTrue(seen.clipped)
            assertFalse(seen.printed)
            for (now in 0L..600L step 100) assertNull(zoom.update(seen, invalid, w, h, now) { small.box })
        }
    }

    @Test fun shortTicketOnTallScreenToleratesHandShakeButKeepsTheFarEdge() {
        val camera = AutoZoom(1f, 6f)
        val gray = IntArray(576 * 1280)
        fun update(t: Long, x: Int) = camera.update(
            Observation(Paper(x, 500, x + 280, 780), true, true), gray, 576, 1280, t
        ) { null }
        assertNull(update(0, 148))
        assertNull(update(70, 166))
        assertNull(update(140, 148))
        val ratio = requireNotNull(update(210, 166))
        assertTrue(ratio > 1.4f)
        assertTrue((446 - 288) * ratio <= 576 * .40f)
    }

    @Test fun requiresConsistentPositionAndContinuousFrames() {
        assertNull(zoom.frame(0))
        assertNull(zoom.frame(120))
        assertNull(zoom.frame(180, small.copy(box = Paper(180, 200, 220, 280))))
        assertNull(zoom.frame(300))
        assertNull(zoom.frame(800))
        assertNull(zoom.frame(920))
        assertEquals(2.5f, zoom.frame(980)!!, .001f)
    }

    @Test fun respectsHardwareLimitAndLeavesNormalAndPeripheralReceiptsAlone() {
        for (box in listOf(Paper(60, 55, 300, 425), Paper(166, 60, 194, 420),
                Paper(12, 200, 52, 280), Paper(0, 0, 360, 480))) {
            for (now in 0L..600L step 100) assertNull(zoom.frame(now, small.copy(box = box)))
        }
        for (now in 0L..600L step 100) {
            assertNull(zoom.frame(now, small.copy(clipped = true)))
            assertNull(zoom.frame(now, small.copy(printed = false)))
        }
        val limited = AutoZoom(1f, 1.6f)
        val unsupported = AutoZoom(1f, 1f)
        for (now in 0L..180L step 60) {
            assertNull(unsupported.frame(now))
            if (now == 180L) assertEquals(1.6f, limited.frame(now)!!, .001f)
            else assertNull(limited.frame(now))
        }
    }

    @Test fun offCenterPaperKeepsAMarginInEitherOrientation() {
        for (rotated in listOf(false, true)) {
            val w = if (rotated) 480 else 360
            val h = if (rotated) 360 else 480
            val box = if (rotated) Paper(200, 90, 280, 130) else Paper(90, 200, 130, 280)
            val camera = AutoZoom(1f, 5f)
            fun frame(now: Long) = camera.update(small.copy(box = box), table, w, h, now) { null }
            assertNull(frame(0))
            assertNull(frame(100))
            assertEquals(1.6f, frame(200)!!, .001f)
        }
    }

    @Test fun zoomDoesNotAccumulateAndBriefLossDoesNotUndoIt() {
        for (lost in listOf(empty, Observation(null, false, true, clipped = true))) {
            val camera = AutoZoom(2f, 8f)
            for (now in 0L..900L step 100) assertNull(camera.frame(now))
            assertNull(camera.frame(1000, lost))
            assertNull(camera.frame(1300, lost))
            assertNull(camera.frame(1500, small.copy(printed = false)))
            for (now in 1600L..2200L step 100) assertNull(camera.frame(now, lost))
            assertEquals(1f, camera.frame(2300, lost))
        }
    }

    @Test fun faintPrintCanGuideZoomBeforeFocusButBlankPaperCannot() {
        val probe = SmallReceiptProbe()
        val detector = ReceiptDetector()
        for (faint in listOf(false, true)) {
            val gray = IntArray(360 * 480) {
                val x = it % 360 - 160
                val y = it / 360 - 200
                when {
                    x !in 0..39 || y !in 0..79 -> 52
                    faint && x in 5..35 && x % 6 < 2 && y % 10 in 4..6 -> 201
                    else -> 220
                }
            }
            val seen = detector.observe(gray, 360, 480)
            assertFalse(seen.printed)
            assertEquals(small.box, seen.box)
            for (now in 0L..180L step 60) {
                val ratio = zoom.update(seen, gray, 360, 480, now) { probe.find(gray, 360, 480, seen.box) }
                if (faint && now == 180L) assertEquals(2.5f, ratio!!, .001f) else assertNull(ratio)
            }
        }
    }

    @Test fun tinyPrintedSlipCanRequestZoomButNotFireTheShutter() {
        val w = 360
        val h = 480
        val gray = IntArray(w * h) {
            val x = it % w - 168
            val y = it / w - 216
            when {
                x !in 0..23 || y !in 0..47 -> 52
                x in 3..20 && x % 4 == 0 && y % 8 in 3..5 -> 33
                else -> 222
            }
        }
        val seen = ReceiptDetector().observe(gray, w, h)
        assertFalse(seen.printed)
        val probe = SmallReceiptProbe()
        assertEquals(Paper(168, 216, 192, 264), probe.find(gray, w, h))
        assertNull(probe.find(IntArray(w * h) { 52 }, w, h))
        val shutter = AutoShutter()
        for (now in 0L..300L step 150) {
            val ratio = zoom.update(seen, gray, w, h, now) { probe.find(gray, w, h) }
            if (now == 300L) assertEquals(2.5f, ratio!!, .001f) else assertNull(ratio)
            assertNotEquals(AutoShutter.State.CAPTURE, shutter.update(gray, w, h, seen, now))
        }
    }
}
