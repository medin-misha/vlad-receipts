package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class CameraDetectorTest {
    private val w = 640
    private val h = 960
    private val slip = Paper(264, 422, 320, 492)

    private fun photo(ink: Int) = IntArray(w * h) {
        val x = it % w - slip.left
        val y = it / w - slip.top
        when {
            x !in 0 until slip.width || y !in 0 until slip.height -> 60
            x in 6..49 && y in 7..62 && y % 10 < 4 && x % 6 < 2 -> ink
            else -> 220
        }
    }

    @Test fun stableContourSkipsInferenceButMotionLossAndFreshRunsDoNot() {
        var calls = 0
        val detector = CameraDetector { _, _, _ -> calls++; null }
        val schedule = SegmentationCadence()
        val sheet = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                x !in 130..520 || y !in 80..880 -> 50
                x in 150..480 && x % 9 < 3 && y % 22 < 9 -> 35
                else -> 220
            }
        }
        for (t in 0L..540L step 60) {
            assertTrue(detector.observe(sheet, w, h, schedule, t).printed)
        }
        assertEquals(2, calls)
        val different = sheet.clone()
        different.fill(140, 400 * w, 520 * w)
        detector.observe(different, w, h, schedule, 600)
        assertEquals(3, calls)
        val blank = IntArray(w * h) { 50 }
        detector.observe(blank, w, h, schedule, 660)
        detector.observe(blank, w, h, schedule, 720)
        assertEquals(4, calls)
        detector.observe(sheet, w, h, schedule, 780)
        detector.observe(sheet, w, h, SegmentationCadence(), 840)
        detector.observe(sheet, w, h) // JPEG
        assertEquals(7, calls)
    }

    @Test fun tinyReceiptStillUsesTheModelOnEachFrame() {
        var calls = 0
        val detector = CameraDetector { _, _, _ -> calls++; slip }
        val schedule = SegmentationCadence()
        for (t in 0L..180L step 60) assertEquals(slip, detector.observe(photo(40), w, h, schedule, t).box)
        assertEquals(4, calls)
    }

    @Test fun torchOnWoodDoesNotHideTheEndsOfATiltedRollWithAFoldedCorner() {
        val width = 591
        val height = 1280
        val hint = Paper(175, 96, 420, 1024)
        fun scene(cut: Boolean, prices: Boolean, shade: Int): IntArray {
            val noise = java.util.Random(42)
            return IntArray(width * height) {
                val x = it % width
                val y = it / width
                val u = x - 175 - y / 18
                val v = y - 112 + x / 19
                val d = (y - 610) / 520.0
                val sheet = u in 0..188 && v < 925 && (cut || v >= 0) && (cut || u - v < 163)
                val light = when {
                    prices && y in 501..899 && x in 441..549 && y % 25 < 9 && x % 7 < 3 -> 40.0
                    sheet && v % 28 < 9 && u in 17..169 && u % 10 < 3 -> 64.0
                    sheet -> 219 - shade * d * d
                    y > 1090 - x / 18 -> 103.0
                    else -> maxOf(42.0, 182 - (if (shade == 42) 90 else 68) * d * d +
                        13 * (x - 300) / 300.0) + 6 * kotlin.math.sin(y / 4.0 + x / 52.0)
                }
                (light + noise.nextGaussian() * (if (sheet) 4 else 7)).toInt().coerceIn(0, 255)
            }
        }
        for (shade in listOf(42, 70)) {
            val frame = scene(false, false, shade)
            val rotated = IntArray(frame.size) { frame[(height - 1 - it % height) * width + it / height] }
            for ((pixels, stride) in listOf(frame to width, rotated to height)) {
                val detector = CameraDetector { _, _, _ ->
                    if (stride == width) hint else Paper(256, 175, 1184, 420)
                }
                val seen = detector.observe(pixels, stride, pixels.size / stride)
                assertFalse(seen.clipped)
                assertTrue(seen.printed)
                val paper = requireNotNull(seen.box)
                assertTrue("$paper", paper.isLongRoll(stride, pixels.size / stride))
                assertNull(detector.clippedSheet)
                val gate = AutoShutter()
                for (time in 0L..600L step 60) {
                    if (gate.update(pixels, stride, pixels.size / stride, seen, time) == AutoShutter.State.CAPTURE)
                        break
                    gate.focus?.result = FocusResult.SUCCESS
                }
                assertNotNull(gate.captured)
            }
        }
        val detector = CameraDetector { _, _, _ -> hint }
        assertTrue(detector.observe(scene(true, false, 70), width, height).clipped)
        assertTrue(detector.observe(scene(false, true, 42), width, height).clipped)
    }

    @Test fun smallMaskRefinesToOriginalPixelsEvenBelowOnePercent() {
        val gray = photo(40)
        assertFalse(ReceiptDetector().observe(gray, w, h).printed)
        val detector = CameraDetector { _, _, _ -> Paper(264, 420, 320, 492) }
        val seen = detector.observe(gray, w, h)
        assertEquals(slip, seen.box)
        // The global detector cannot find this receipt a second time at save.
        assertNull(receiptCrop(gray, w, h))
        val crop = requireNotNull(receiptCrop(gray, w, h, verified = seen.box))
        assertEquals(Paper(260, 418, 324, 496), crop.bounds)
        assertTrue(seen.printed)
        assertNull(detector.zoomHint)
    }

    @Test fun blurryHintCanRequestZoomButCannotReleaseTheShutter() {
        val gray = photo(208)
        val detector = CameraDetector { _, _, _ -> slip }
        val zoom = AutoZoom(1f, 4f)
        val shutter = AutoShutter()
        for (now in 0L..900L step 90) {
            val seen = detector.observe(gray, w, h)
            assertFalse(seen.printed)
            val requested = zoom.update(seen, gray, w, h, now) { detector.zoomHint }
            if (now == 180L) assertEquals(2.5f, requested)
            assertNotEquals(AutoShutter.State.CAPTURE, shutter.update(gray, w, h, seen, now))
        }
    }

    @Test fun emptyPredictionPreservesFallbackAndDoesNotReuseLastHint() {
        var guess: Paper? = slip
        val detector = CameraDetector { _, _, _ -> guess }
        detector.observe(photo(202), w, h)
        assertNotNull(detector.zoomHint)
        guess = null
        val blank = IntArray(w * h) { 70 }
        assertEquals(ReceiptDetector().observe(blank, w, h), detector.observe(blank, w, h))
        assertNull(detector.zoomHint)
    }

    @Test fun blankPaperDoesNotGetDirectedZoomEvenIfModelIsConfident() {
        val detector = CameraDetector { _, _, _ -> slip }
        val seen = detector.observe(photo(220), w, h)
        assertFalse(seen.printed)
        assertNull(detector.zoomHint)
    }

    @Test fun neverZoomIntoAnAlreadyClippedRoll() {
        val gray = IntArray(w * h) { if (it % w in 190..449 && it / w < 820) 220 else 40 }
        val detector = CameraDetector { _, _, _ -> slip }
        assertTrue(detector.observe(gray, w, h).clipped)
        assertNull(detector.zoomHint)
    }

    @Test fun acceptsMeanMaskConfidenceStartingAtSeventyPercent() {
        val mask = ReceiptMask()
        fun bounds(low: Float, high: Float) = mask.bounds(FloatArray(80 * 80) {
            when {
                it % 80 !in 30..39 || it / 80 !in 20..39 -> 0f
                it % 2 == 0 -> low
                else -> high
            }
        }, w, h)
        val expected = Paper(240, 240, 320, 480)
        assertEquals(expected, bounds(.70f, .70f))
        assertEquals(expected, bounds(.60f, .80f))
        assertNull(bounds(.60f, .79f))
    }

    @Test fun mapLargestConfidentComponentBackToSensorWithoutJoiningNoise() {
        val mask = ReceiptMask()
        fun scene(left: Int, probability: Float) = FloatArray(80 * 80) {
            when {
                it % 80 in left until left + 8 && it / 80 in 36..42 -> probability
                it % 80 in 50..53 && it / 80 in 31..34 -> .98f
                else -> .02f
            }
        }
        assertEquals(Paper(264, 432, 328, 516), mask.bounds(scene(33, .9f), w, h))
        assertNull(mask.bounds(scene(0, .9f), w, h))
        assertNull(mask.bounds(FloatArray(6400) { .55f }, w, h))
    }
}
