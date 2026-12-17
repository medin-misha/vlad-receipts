package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FocusSweepTest {
    private val w = 640
    private val h = 1000
    private val long = Paper(90, 50, 290, 850)
    private val threshold = long.copy(bottom = 750)
    private val gray = IntArray(w * h) { 210 }

    private fun plan(box: Paper = long) = checkNotNull(FocusSweep.plan(gray, w, h, box))

    @Test fun splitThePaperEvenWhenNoStrokesSurviveAtTheEnds() {
        for (box in listOf(threshold, long)) {
            val sweep = plan(box)
            assertEquals(3, sweep.targets.size)
            for ((i, target) in sweep.targets.withIndex()) {
                assertEquals((box.left + box.right) / 2f, target.x * w, .01f)
                assertEquals(box.top + box.height * (i + .5f) / 3, target.y * h, 1f)
            }
            assertEquals(box, sweep.paper(w, h))
            val retry = checkNotNull(FocusSweep.plan(gray, w, h, box, sweep.targets.first()))
            assertNotEquals(sweep.targets.first(), retry.targets.first())
            assertTrue(retry.targets.first().y * h < box.top + box.height / 3f)
            assertEquals(sweep.targets.drop(1), retry.targets.drop(1))
        }
    }

    @Test fun preferPrintOverAnEmptyGutterInEveryBand() {
        for (y in 50 until 850) for (x in 115..150) {
            if (x % 5 == 0 && y % 10 < 4) gray[y * w + x] = 30
        }
        val sweep = plan()
        assertTrue(sweep.targets.all { it.x * w in 115f..151f })
        val rotated = sweep.rotated(90)
        assertTrue(rotated.horizontal)
        assertEquals(.08f, sweep.meterSize, .001f)
        assertEquals(sweep.meterSize, rotated.meterSize, .001f)
        assertEquals(Paper(90, 150, 290, 950), rotated.paper(w, h))
        assertEquals(sweep.targets.map { it.rotated(90) }, rotated.targets)
        val sensor = checkNotNull(FocusSweep.plan(gray, h, w, Paper(50, 90, 850, 290)))
        assertTrue(sensor.horizontal)
        assertEquals(long, sensor.rotated(270).rotated(90).paper(w, h))
    }

    @Test fun ordinaryReceiptsUseOneShotEvenWhenTheyFillThePreview() {
        for (box in listOf(long.copy(right = 440), long.copy(bottom = 650),
            threshold.copy(bottom = threshold.bottom - 1), Paper(130, 10, 510, 990))) {
            assertNull(FocusSweep.plan(gray, w, h, box))
            val sideways = Paper(box.top, box.left, box.bottom, box.right)
            assertNull(FocusSweep.plan(gray, h, w, sideways))
        }
    }

    @Test fun exampleProportionsUseThreeShotsInBothOrientations() {
        val frame = IntArray(576 * 1280)
        val upright = Paper(158, 144, 368, 1056)
        val sideways = Paper(224, 158, 1136, 368)
        assertEquals(3, FocusSweep.plan(frame, 576, 1280, upright)?.targets?.size)
        assertEquals(3, FocusSweep.plan(frame, 1280, 576, sideways)?.targets?.size)
    }

    @Test fun noSweepForSmallShortOrUnboundedPaper() {
        for (box in listOf(Paper(110, 30, 230, 480), Paper(10, 10, 510, 810), Paper(0, 0, w, h))) {
            assertNull(FocusSweep.plan(gray, w, h, box))
        }
    }

    @Test fun automaticShutterUsesOneFocusPointForAnOrdinaryReceipt() {
        val box = Paper(120, 40, 440, 960)
        for (y in 60 until 940) for (x in 140 until 420) {
            if (x % 6 < 3 && y % 24 < 8) gray[y * w + x] = 40
        }
        val shutter = AutoShutter()
        val seen = ReceiptDetector.Observation(box, printed = true, visible = true)
        for (t in 0L..1500L step 150L) {
            if (shutter.update(gray, w, h, seen, t) == AutoShutter.State.CAPTURE) break
            shutter.focus?.result = FocusResult.SUCCESS
        }
        assertNotNull(shutter.captured)
        assertNull(checkNotNull(shutter.focus).sweep)
    }

    @Test fun automaticShutterLocksTheFirstAreaBeforeCaptureAndKeepsTheRest() {
        for (y in 70 until 830) for (x in 110..272) {
            if (x % 6 < 3 && y % 24 < 8) gray[y * w + x] = 40
        }
        val shutter = AutoShutter()
        val seen = ReceiptDetector.Observation(long, printed = true, visible = true)
        for (t in 0L..1500L step 150L) {
            if (shutter.update(gray, w, h, seen, t) == AutoShutter.State.CAPTURE) break
            shutter.focus?.result = FocusResult.SUCCESS
        }
        assertNotNull(shutter.captured)
        val request = checkNotNull(shutter.focus)
        val sweep = checkNotNull(request.sweep)
        assertEquals(request.target, sweep.targets.first())
        assertEquals(3, sweep.targets.size)
    }

    @Test fun everyExposureFollowsItsOwnLockIncludingTheFirstManualOne() = runBlocking {
        for (sweep in listOf(plan(), plan(threshold))) for (automatic in listOf(true, false)) {
            var locked = sweep.targets.first().takeIf { automatic }
            val photos = mutableListOf<FocusTarget>()
            val steps = mutableListOf<Int>()
            assertTrue(sweep.capture(automatic, { true }, { steps.add(it) }, {
                assertNull(locked)
                locked = it
                FocusResult.SUCCESS
            }, {
                photos.add(checkNotNull(locked))
                locked = null
                true
            }))
            assertEquals(sweep.targets, photos)
            assertEquals(listOf(1, 2, 3), steps)
        }
    }

    @Test fun skipLostLocksAndStopOnCancellationOrUnsupportedMetering() = runBlocking {
        val sweep = plan()
        for (miss in listOf(null, FocusResult.FAILED)) {
            var photos = 0
            assertTrue(sweep.capture(true, { true }, {}, { miss }, { photos++; true }))
            assertEquals(1, photos)
            photos = 0
            val attempts = mutableListOf<FocusTarget>()
            assertTrue(sweep.capture(false, { true }, {}, {
                attempts.add(it)
                if (attempts.size == 1) miss else FocusResult.SUCCESS
            }, { photos++; true }))
            assertEquals(sweep.targets, attempts)
            assertEquals(2, photos)
        }
        assertFalse(sweep.capture(false, { true }, {}, { FocusResult.UNSUPPORTED }, { fail(); true }))
        var active = true
        assertFalse(sweep.capture(false, { active }, {}, {
            active = false
            FocusResult.SUCCESS
        }, { fail(); true }))
    }

    @Test fun firstLockAndRemainingTargetsFollowTheViewfinderAtEveryRotation() {
        for (rotation in listOf(0, 90, 180, 270)) for (horizontal in listOf(true, false)) {
            val box = if (horizontal) Paper(50, 90, 850, 290) else long
            val width = if (horizontal) h else w
            val height = if (horizontal) w else h
            val sweep = checkNotNull(FocusSweep.plan(gray, width, height, box, rotation = rotation))
            val view = sweep.rotated(rotation)
            val positions = view.targets.map { if (view.horizontal) it.x else it.y }
            assertTrue(positions[0] < positions[1] && positions[1] < positions[2])
        }
    }

    @Test fun lateDetectionAddsOnlyTheTwoUncoveredAreas() = runBlocking {
        for (sweep in listOf(plan(), plan().rotated(90))) for (first in sweep.targets) {
            val steps = mutableListOf<Int>()
            val locks = mutableListOf<FocusTarget>()
            var photos = 1
            assertTrue(sweep.capture(true, { true }, { steps.add(it) }, {
                locks.add(it)
                FocusResult.SUCCESS
            }, { photos++; true }, firstPhoto = first))
            assertEquals(3, photos)
            assertEquals(sweep.targets - first, locks)
            assertEquals(listOf(2, 3), steps)
        }
    }

    @Test fun missingMiddleLockStillAllowsTheBottomExposure() = runBlocking {
        val sweep = plan()
        var photos = 0
        assertTrue(sweep.capture(true, { true }, {}, {
            if (it == sweep.targets[1]) FocusResult.FAILED else FocusResult.SUCCESS
        }, { photos++; true }))
        assertEquals(2, photos)
    }

    @Test fun bothSeamsRequireWhitespaceNearTheirOwnBoundary() {
        val count = plan().targets.size
        val cuts = focusCuts(1200, count) { it in 410..420 || it in 780..790 }
        assertArrayEquals(intArrayOf(0, 413, 788, 1200), cuts)
        assertNull(focusCuts(1200, count) { it in 410..420 })
        assertNull(focusCuts(1200, count) { it in 595..605 })
    }
}
