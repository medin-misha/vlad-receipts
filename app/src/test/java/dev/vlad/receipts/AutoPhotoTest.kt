package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class AutoPhotoTest {
    private val w = 360
    private val h = 480
    private val detector = ReceiptDetector()

    private fun image(
        left: Int = 75, top: Int = 36, paper: Int = 225, background: Int = 65,
        print: Boolean = true, tilt: Int = 0
    ) = IntArray(w * h) {
        val x = it % w - left - (it / w - h / 2) * tilt / 100
        val y = it / w - top
        when {
            x !in 0..209 || y !in 0..407 -> background
            print && y in 25..385 && y % 25 < 9 && x % 7 in 1..3 &&
                (x in 17..100 || x in 150..190) -> 38
            else -> paper
        }
    }

    @Test fun recognizesPaperWithPrintAcrossExposuresAndOrientations() {
        for (frame in listOf(image(), image(tilt = 7), image(paper = 162), image(background = 220))) {
            assertNotNull(detector.find(frame, w, h))
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            assertNotNull(detector.find(rotated, h, w))
        }
    }

    @Test fun ignoresClippedPaperAndEmptyOrLowContrastFrames() {
        for (frame in listOf(
            image(left = -12), image(top = -22), image(print = false), image(background = 225),
            image(paper = 92), IntArray(w * h) { 210 }, IntArray(w * h) { (it % 29) * 7 }
        )) {
            assertNull(detector.find(frame, w, h))
        }
    }

    @Test fun longNarrowRollWithWeakContrastTriggersInEitherOrientation() {
        val roll = IntArray(w * h) {
            val x = it % w - 164
            val y = it / w
            when {
                x !in 0..31 || y !in 35..444 -> 218
                y % 15 < 5 && x in 3..28 && x % 4 == 1 -> 40
                else -> 225
            }
        }
        assertNotNull(detector.find(roll, w, h))
        val rotated = IntArray(roll.size) { roll[(h - 1 - it % h) * w + it / h] }
        assertNotNull(detector.find(rotated, h, w))
    }

    private fun smallSlip(width: Int, height: Int, left: Int = 140, print: Boolean = true) =
        IntArray(w * h) {
            val col = it % w - left
            val row = it / w - 190
            val x = if (width > height) row else col
            val y = if (width > height) width - 1 - col else row
            when {
                col !in 0 until width || row !in 0 until height -> 65
                print && x in 3 until minOf(width, height) - 3 && x % 5 == 0 && y % 10 in 4..6 -> 38
                else -> 225
            }
        }

    // Horizontal print independent of the shape of the paper. Short tickets can
    // have just a merchant, date and total, with generous unprinted margins.
    private fun ticket(width: Int, height: Int, rows: Int = 3, left: Int = 110,
                       halo: Int = 55, ink: Int = 42) = IntArray(w * h) {
        val x = it % w - left
        val y = it / w - 180
        val line = (y - height / 4) / 10
        when {
            x !in 0 until width || y !in 0 until height ->
                if (it % w in 45..315 && it / w in 75..405) halo else 55
            y >= height / 4 && line in 0 until rows && (y - height / 4) % 10 < 4 &&
                x in 9 + line * 3 until width - 8 && (x + line) % 6 < 2 -> ink
            else -> 222
        }
    }

    @Test fun compactTicketsFocusAndFireOnceInBothSensorOrientations() {
        for ((width, height) in listOf(96 to 96, 114 to 72, 78 to 130, 64 to 60)) {
            val frame = ticket(width, height)
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            for ((gray, stride) in listOf(frame to w, rotated to h)) {
                val rows = gray.size / stride
                val seen = detector.observe(gray, stride, rows)
                val box = requireNotNull(seen.box)
                assertTrue("$width x $height, stride $stride", seen.printed)
                assertEquals(width * height, box.width * box.height)
                val gate = AutoShutter()
                fun step(t: Long) = gate.update(gray, stride, rows, seen, t)
                assertEquals(State.STEADY, step(0))
                assertEquals(State.FOCUSING, step(150))
                val request = requireNotNull(gate.focus)
                assertEquals(FocusPass.TEXT, request.pass)
                assertEquals((box.left + box.right) / (2f * stride), request.target.x, .0001f)
                assertEquals((box.top + box.bottom) / (2f * rows), request.target.y, .0001f)
                request.result = FocusResult.SUCCESS
                assertEquals(State.EXPOSURE, step(300))
                assertEquals(State.EXPOSURE, step(450))
                assertEquals(State.CAPTURE, step(600))
                val waiting = AutoShutter(requireNotNull(gate.captured))
                assertEquals(State.WAITING, waiting.update(gray, stride, rows, seen, 750))
            }
        }
    }

    @Test fun compactPaperIsSeparatedFromTheBrighterPoolOfTorchLight() {
        for (halo in listOf(135, 205)) {
            for ((width, height) in listOf(100 to 78, 150 to 138)) {
                val frame = ticket(width, height, rows = 5, halo = halo)
                val box = ReceiptDetector.Paper(110, 180, 110 + width, 180 + height)
                assertEquals(box, detector.find(frame, w, h))
                assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
            }
        }
    }

    private fun edgeLight(level: Int, left: Int = 110, rows: Int = 3): IntArray {
        val frame = ticket(100, 78, left = left, rows = rows)
        for (y in 75..405) for (x in 0 until w) {
            if (frame[y * w + x] == 55) frame[y * w + x] = level
        }
        return frame
    }

    @Test fun torchLightReachingBothEdgesDoesNotResetFocusOnACompleteTicket() {
        val gate = AutoShutter()
        val box = ReceiptDetector.Paper(110, 180, 210, 258)
        for ((i, frame) in listOf(ticket(100, 78), edgeLight(160), edgeLight(205),
            ticket(100, 78, halo = 160), edgeLight(192)).withIndex()) {
            val seen = detector.observe(frame, w, h)
            assertFalse(seen.clipped)
            assertTrue(seen.printed)
            assertEquals(box, seen.box)
            val state = gate.update(frame, w, h, seen, i * 150L)
            if (i == 1) requireNotNull(gate.focus).result = FocusResult.SUCCESS
            if (i == 4) assertEquals(State.CAPTURE, state)
        }
    }

    @Test fun noisyTableAtTheEdgeStillRevealsAllFourTicketEdges() {
        val frame = edgeLight(160)
        val random = java.util.Random(27)
        for (i in frame.indices) frame[i] += (random.nextGaussian() * 6).toInt()
        assertEquals(ReceiptDetector.Paper(110, 180, 210, 258), detector.find(frame, w, h))
    }

    private fun litRoll(level: Int, top: Int = 36, print: Boolean = true) =
        image(top = top, print = print).also { frame ->
            for (y in 92..388) for (x in 0 until w) {
                if (frame[y * w + x] == 65) frame[y * w + x] = level
            }
        }

    @Test fun completeRollSurvivesSideLightingAndThinReflectionsInBothOrientations() {
        val whiteLine = image()
        for (x in 0 until 75) whiteLine[235 * w + x] = 225
        val reflection = image()
        for (y in 235..241) for (x in 285 until w) reflection[y * w + x] = 190
        for (frame in listOf(whiteLine, reflection, litRoll(185), litRoll(205))) {
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            assertEquals(ReceiptDetector.Paper(75, 36, 285, 444), detector.find(frame, w, h))
            assertNull(detector.clippedSheet)
            assertEquals(ReceiptDetector.Paper(36, 75, 444, 285), detector.find(rotated, h, w))
            assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
        }
    }

    @Test fun torchOnNoisyTableKeepsShadedEndsOfLongRoll() {
        val frame = litRoll(185)
        val random = java.util.Random(27)
        for (i in frame.indices) {
            if (frame[i] == 225) frame[i] -= 24 * kotlin.math.abs(i / w - 240) / 204
            frame[i] += (random.nextGaussian() * 4).toInt()
        }
        assertEquals(ReceiptDetector.Paper(75, 36, 285, 444), detector.find(frame, w, h))
    }

    @Test fun brighterRollCannotHideCutEdgesOrAPriceColumnOnDarkerPaper() {
        val prices = litRoll(185)
        for (y in 120..350) for (x in 300..350) {
            if (y % 25 < 9 && x % 7 in 1..3) prices[y * w + x] = 42
        }
        for (frame in listOf(prices, litRoll(185, top = -20), litRoll(185, top = 92),
            litRoll(185, print = false), image(left = 1), image(left = 150))) {
            val seen = detector.observe(frame, w, h)
            assertTrue(seen.clipped)
            assertFalse(seen.printed)
        }
    }

    @Test fun pulsingCompactOutlineCannotRestartFocusOnStationaryText() {
        val gate = AutoShutter()
        val frame = ticket(100, 78)
        val seen = detector.observe(frame, w, h)
        val expanded = seen.copy(box = ReceiptDetector.Paper(105, 175, 215, 263))
        for (i in 0..6) {
            val state = gate.update(frame, w, h, if (i % 3 == 2) expanded else seen, i * 90L)
            if (i == 1) requireNotNull(gate.focus).result = FocusResult.SUCCESS
            if (state == State.CAPTURE) break
        }
        assertNotNull(gate.captured)
    }

    @Test fun movingTextInsideAnExpandingOutlineStillCancelsFocus() {
        val gate = AutoShutter()
        val frame = ticket(100, 78)
        feed(gate, frame, 0)
        feed(gate, frame, 150)
        requireNotNull(gate.focus).result = FocusResult.SUCCESS
        val expanded = ReceiptDetector.Observation(ReceiptDetector.Paper(105, 175, 215, 263), true, true)
        val moved = ticket(100, 78, left = 113)
        assertEquals(State.STEADY, gate.update(moved, w, h, expanded, 300))
        assertNull(gate.focus)
    }

    @Test fun repeatingExposureOnSharpCompactTextCanSettleWithoutRestartingFocus() {
        val frame = ticket(150, 128, rows = 7)
        val gate = AutoShutter()
        val darker = IntArray(frame.size) { frame[it] - 12 }
        feed(gate, frame, 0)
        feed(gate, frame, 150)
        val request = requireNotNull(gate.focus)
        request.result = FocusResult.SUCCESS
        for (i in 2..8) {
            assertEquals(State.EXPOSURE, feed(gate, if (i % 2 == 0) frame else darker, i * 150L))
        }
        assertEquals(State.CAPTURE, feed(gate, darker, 1350))
        assertSame(request, gate.focus)
    }

    @Test fun aBrighterCenterNeverOverridesRealClippingOrOtherPrintedRows() {
        val outsidePrint = edgeLight(165)
        for (y in 145..158) for (x in 135..255) {
            if (x % 6 < 3) outsidePrint[y * w + x] = 45
        }
        for (frame in listOf(outsidePrint, edgeLight(165, left = 0), edgeLight(165, left = 279),
            edgeLight(165, rows = 0))) {
            val gate = AutoShutter()
            for (t in 0L..1800L step 150) {
                assertNotEquals(State.CAPTURE, feed(gate, frame, t))
                gate.focus?.result = FocusResult.SUCCESS
            }
            assertNull(gate.captured)
        }
    }

    @Test fun brighterPatchCannotRemoveOtherItemsFromALargeSheet() {
        val frame = ticket(100, 78, rows = 5, halo = 170)
        for (y in 100..380) for (x in 65..101) {
            if (y % 20 < 7 && x % 6 < 2) frame[y * w + x] = 38
        }
        assertEquals(ReceiptDetector.Paper(45, 75, 316, 406), detector.find(frame, w, h))
    }

    @Test fun visiblePrintCanTriggerWithoutCountingTextLines() {
        for (rows in 1..2) for (height in listOf(80, 240)) {
            val frame = ticket(96, height, rows = rows)
            assertEquals(ReceiptDetector.Paper(110, 180, 206, 180 + height), detector.find(frame, w, h))
            assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            assertTrue(detector.observe(rotated, h, w).printed)
        }
    }

    @Test fun onePrintedLineCanTriggerOnAPaleTableButIsolatedNoiseCannot() {
        val frame = ticket(96, 80, rows = 1)
        for (i in frame.indices) if (frame[i] == 55) frame[i] = 222
        assertEquals(ReceiptDetector.Paper(0, 0, w, h), detector.observe(frame, w, h).box)
        assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
        for (i in frame.indices) if (i / w != 200) frame[i] = 222
        assertFalse(detector.observe(frame, w, h).printed)
    }

    @Test fun compactPaperStillNeedsUncutEdgesAndVisibleInk() {
        for (frame in listOf(ticket(96, 80, rows = 0),
            ticket(96, 80, left = 0), ticket(96, 80, ink = 212), ticket(39, 39))) {
            val gate = AutoShutter()
            for (t in 0L..1500L step 150) {
                assertNotEquals(State.CAPTURE, feed(gate, frame, t))
                gate.focus?.result = FocusResult.SUCCESS
            }
            assertNull(gate.captured)
        }
    }

    @Test fun smallPrintedReceiptsTriggerAfterFocusInEitherOrientation() {
        // 72 px is 15% of the long edge. The first slip covers less than 2% of the frame.
        for (frame in listOf(smallSlip(32, 72), smallSlip(90, 96), smallSlip(72, 32))) {
            assertNotNull(detector.find(frame, w, h))
            assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
        }
    }

    @Test fun smallSlipStillRequiresAreaLengthPrintAndUncutEdges() {
        assertNull(detector.find(smallSlip(20, 72), w, h))
        // Below 15% only compact paper can pass, and it still needs 12%.
        assertNull(detector.find(smallSlip(39, 71), w, h))
        assertNotNull(detector.find(smallSlip(50, 71), w, h))
        assertNull(detector.find(smallSlip(50, 57), w, h))
        assertNotNull(detector.find(smallSlip(50, 58), w, h))
        val blank = detector.observe(smallSlip(32, 72, print = false), w, h)
        assertTrue(blank.visible)
        assertFalse(blank.printed)
        val clipped = detector.observe(smallSlip(32, 72, left = -2), w, h)
        assertTrue(clipped.clipped)
        assertFalse(clipped.printed)
    }

    @Test fun brighterCenterOfDarkTableDoesNotHideSmallSlip() {
        val frame = smallSlip(32, 72)
        for (y in 90 until 390) for (x in 60 until 300) {
            if (frame[y * w + x] == 65) frame[y * w + x] = 90
        }
        assertEquals(ReceiptDetector.Paper(140, 190, 172, 262), detector.find(frame, w, h))
    }

    @Test fun textWithoutContourCanTriggerOcrAndPreventsDuplicates() {
        val frame = image(background = 225)
        assertNull(detector.find(frame, w, h))
        assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
        val waiting = AutoShutter(PreviewSample(frame, w))
        for (t in 0L..3000L step 150L) assertEquals(State.WAITING, feed(waiting, frame, t))
        val empty = IntArray(w * h) { 225 }
        assertEquals(State.SEARCHING, feed(AutoShutter(), empty, 0))
        assertEquals(State.SEARCHING, feed(waiting, empty, 3150))
        assertEquals(State.REMOVED, feed(waiting, empty, 3300))
    }

    private fun feed(gate: AutoShutter, frame: IntArray, time: Long): State {
        return gate.update(frame, w, h, detector.observe(frame, w, h), time)
    }

    private fun capture(gate: AutoShutter, frame: IntArray, start: Long): State {
        assertEquals(State.STEADY, feed(gate, frame, start))
        assertEquals(State.FOCUSING, feed(gate, frame, start + 150))
        requireNotNull(gate.focus).result = FocusResult.SUCCESS
        assertEquals(State.EXPOSURE, feed(gate, frame, start + 300))
        assertEquals(State.EXPOSURE, feed(gate, frame, start + 450))
        return feed(gate, frame, start + 600)
    }

    @Test fun earlyFocusOverlapsStabilityButCannotShortenIt() {
        val gate = AutoShutter()
        val frame = image()
        assertEquals(State.STEADY, feed(gate, frame, 0))
        assertNull(gate.focus)
        assertEquals(State.FOCUSING, feed(gate, frame, 150))
        val request = requireNotNull(gate.focus)
        assertEquals(FocusPass.TEXT, request.pass)
        request.result = FocusResult.SUCCESS
        for (t in listOf(195L, 240L, 299L)) {
            assertEquals(State.EXPOSURE, feed(gate, frame, t))
            assertNull(gate.captured)
        }
        assertEquals(State.CAPTURE, feed(gate, frame, 300))
        assertSame(request, gate.focus)
    }

    @Test fun movementAfterEarlyLockRequiresFreshFocusAndExposure() {
        val gate = AutoShutter()
        val frame = image()
        feed(gate, frame, 0)
        feed(gate, frame, 150)
        val original = requireNotNull(gate.focus)
        original.result = FocusResult.SUCCESS
        for (t in listOf(230L, 310L)) assertEquals(State.EXPOSURE, feed(gate, frame, t))
        val shifted = image(left = 45)
        assertEquals(State.STEADY, feed(gate, shifted, 390))
        assertNull(gate.focus)
        assertEquals(State.FOCUSING, feed(gate, shifted, 540))
        val next = requireNotNull(gate.focus)
        assertNotSame(original, next)
        assertEquals(State.FOCUSING, feed(gate, shifted, 840))
        next.result = FocusResult.SUCCESS
        assertEquals(State.EXPOSURE, feed(gate, shifted, 920))
        assertEquals(State.EXPOSURE, feed(gate, shifted, 1000))
        assertEquals(State.CAPTURE, feed(gate, shifted, 1080))
    }

    @Test fun onlyStableFocusedFramesCanTriggerOnce() {
        val gate = AutoShutter()
        val sheet = image()
        assertEquals(State.CAPTURE, capture(gate, sheet, 0))
        for (t in 1050L..2100L step 150L) assertEquals(State.WAITING, feed(gate, sheet, t))
    }

    @Test fun movingSheetMustSettleEvenWhenPrintIsAlreadyVisible() {
        for (previous in listOf(null, PreviewSample(image(left = 120), w))) {
            val gate = AutoShutter(previous)
            assertEquals(State.SEARCHING, feed(gate, image(left = -30), 0))
            assertEquals(State.SEARCHING, feed(gate, image(left = -5), 150))
            assertEquals(State.STEADY, feed(gate, image(left = 24, tilt = 6), 300))
            assertEquals(State.CAPTURE, capture(gate, image(left = 70), 450))
        }
    }

    @Test fun motionlessBlankSheetCannotTriggerTheShutter() {
        val gate = AutoShutter()
        val blank = image(print = false)
        for (t in 0L..3000L step 200L) assertNotEquals(State.CAPTURE, feed(gate, blank, t))
        assertEquals(State.CAPTURE, capture(gate, image(), 3200))
    }

    @Test fun emptyTableDoesNotShowAFramingErrorOrStartLensHunting() {
        val gate = AutoShutter()
        val empty = IntArray(w * h) { 65 }
        for (t in 0L..2800L step 200) assertEquals(State.SEARCHING, feed(gate, empty, t))
        assertNull(gate.focus)
        assertEquals(State.CAPTURE, capture(gate, image(), 3000))
    }

    @Test fun onlyClippedPaperAsksForMoreSpaceAndCannotFire() {
        val gate = AutoShutter()
        val cut = image(top = -20)
        for (t in 0L..1050L step 150) assertNotEquals(State.CAPTURE, feed(gate, cut, t))
        assertEquals(FocusPass.SEARCH, gate.focus?.pass)
        assertEquals(State.REPOSITION, feed(gate, cut, 1200))
        assertNull(gate.captured)
        assertEquals(State.CAPTURE, capture(gate, image(), 1350))
    }

    @Test fun warningRequiresContinuousClippingEvenAfterALongFocusSearch() {
        val gate = AutoShutter()
        val blank = image(print = false)
        val cut = image(top = -20)
        for (t in 0L..1500L step 150) feed(gate, blank, t)
        assertNotEquals(State.REPOSITION, feed(gate, cut, 1650))
        feed(gate, blank, 1800)
        for (t in 1950L..3000L step 150) assertNotEquals(State.REPOSITION, feed(gate, cut, t))
        assertEquals(State.REPOSITION, feed(gate, cut, 3150))
        assertNotEquals(State.REPOSITION, feed(gate, cut, 3600))
        assertNull(gate.captured)
        assertEquals(State.CAPTURE, capture(gate, litRoll(185), 3750))
    }

    @Test fun largeCloseUpWithOneStripOfTableDoesNotPassAsWholeReceipt() {
        val frame = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                x < 145 -> 61
                y % 25 < 9 && x in 175..300 && x % 7 in 1..3 -> 54
                else -> 191
            }
        }
        assertTrue(detector.observe(frame, w, h).clipped)
        assertTrue(detector.section(frame, w, h).printed)
    }

    @Test fun prefersCenteredPrintAndFocusOverTheFirstOrLastBrightPatch() {
        val center = ReceiptDetector.Paper(140, 190, 220, 290)
        for (print in listOf(true, false)) {
            val frame = smallSlip(80, 100, print = print)
            for (top in listOf(10, 360)) for (y in top until top + 110) for (x in 20..310) {
                frame[y * w + x] = if (print && y % 12 < 4 && x % 6 < 2) 45 else 245
            }
            val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
            assertEquals(center, detector.observe(frame, w, h).box)
            assertEquals(ReceiptDetector.Paper(190, 140, 290, 220), detector.observe(rotated, h, w).box)
        }
    }

    @Test fun brightWallDoesNotHideDimmerPaperOrCauseEdgeWarningsByItself() {
        val wall = IntArray(w * h) { if (it / w < 82) 248 else 105 }
        val empty = detector.observe(wall, w, h)
        assertFalse(empty.clipped)
        assertFalse(empty.visible)
        assertFalse(empty.printed)
        val frame = ticket(100, 78, rows = 5)
        for (i in frame.indices) frame[i] = when (frame[i]) {
            55 -> wall[i]
            222 -> 164
            else -> frame[i]
        }
        assertEquals(ReceiptDetector.Paper(110, 180, 210, 258), detector.find(frame, w, h))
        assertNull(detector.clippedSheet)
        assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
    }

    @Test fun centeredRollSurvivesTableEdgeAndSeparateWallInBothOrientations() {
        // A lit band of wood joins the roll. An unrelated strip of wall
        // touches the bottom of the frame, beyond the dark edge of the table.
        val frame = IntArray(w * h) {
            val y = it / w
            val x = it % w - 112 - y / 22
            when {
                y >= 405 -> 246
                y in 35..382 && x in 0..111 ->
                    if (y % 18 < 6 && x in 8..104 && x % 7 in 1..3) 50 else 210
                y in 170..280 -> 185
                else -> 80
            }
        }
        val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
        assertEquals(ReceiptDetector.Paper(113, 35, 241, 383), detector.find(frame, w, h))
        assertNull(detector.clippedSheet)
        assertEquals(ReceiptDetector.Paper(97, 113, 445, 241), detector.find(rotated, h, w))
        assertEquals(State.CAPTURE, capture(AutoShutter(), frame, 0))
    }

    @Test fun grainOutsideTiltedRollDoesNotHideItsShadedEnds() {
        val width = 591
        val height = 1280
        for (wall in listOf(140, 248)) {
            val random = java.util.Random(42)
            val frame = IntArray(width * height) {
                val x = it % width
                val y = it / width
                val u = x - 178 - y / 23
                val v = y - 110 + x / 19
                val d = (y - 570) / 530.0
                val paper = u in 0..184 && v in 0..926
                val light = when {
                    paper && v % 25 < 8 && u in 16..164 && u % 10 < 3 -> 65.0
                    paper -> 226 - 37 * d * d
                    y > 1090 - x / 18 -> wall.toDouble()
                    else -> 185 - 95 * d * d - 10.0 * x / width
                }
                (light + random.nextGaussian() * (if (paper) 3 else 10)).toInt().coerceIn(0, 255)
            }
            val seen = detector.observe(frame, width, height)
            assertTrue(seen.printed)
            assertFalse(seen.clipped)
            val box = requireNotNull(seen.box)
            assertTrue("$box", box.left in 180..184 && box.top in 89..93)
            assertTrue("$box", box.right in 405..409 && box.bottom in 1024..1028)
        }
    }

    @Test fun peripheralTicketWorksAloneButCannotOverrideAClippedCentralRoll() {
        val frame = image(top = -22)
        val side = smallSlip(48, 96, left = 10)
        assertEquals(ReceiptDetector.Paper(10, 190, 58, 286), detector.find(side, w, h))
        for (i in frame.indices) if (side[i] != 65) frame[i] = side[i]
        val seen = detector.observe(frame, w, h)
        assertTrue(seen.clipped)
        assertFalse(seen.printed)
        assertEquals(ReceiptDetector.Paper(75, 0, 285, 386), detector.clippedSheet)
    }

    @Test fun shortPaperAboveABrightTableEdgeUsesPrintForFocus() {
        val frame = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                y >= 385 -> 185
                x !in 90..265 || y !in 104..295 -> 52
                y % 18 < 7 && x in 110..243 && x % 7 in 1..3 -> 78
                else -> 189
            }
        }
        val first = AutoShutter()
        assertEquals(State.CAPTURE, capture(first, frame, 0))
        val target = requireNotNull(first.focus).target
        assertTrue(target.y * h in 104f..295f)
        val retry = AutoShutter(avoid = target)
        assertEquals(State.CAPTURE, capture(retry, frame, 0))
        assertNotEquals(target, retry.focus?.target)
    }

    @Test fun lensKeepsSearchingForUnreadablePrintEvenOnTheNextReceipt() {
        val soft = image(left = 45, paper = 174, print = false)
        for (gate in listOf(AutoShutter(), AutoShutter(PreviewSample(image(), w)))) {
            for (t in 0L..450L step 150) feed(gate, soft, t)
            val first = requireNotNull(gate.focus)
            assertEquals(FocusPass.SEARCH, first.pass)
            first.result = FocusResult.SUCCESS
            for (t in 600L..2400L step 150) {
                assertEquals(State.FOCUSING, feed(gate, soft, t))
                assertSame(first, gate.focus)
            }
            assertEquals(State.FOCUSING, feed(gate, soft, 2550))
            assertNotSame(first, gate.focus)
            assertNotEquals(first.target, gate.focus!!.target)
            assertNull(gate.captured)
            assertEquals(State.CAPTURE, capture(gate, image(left = 45, paper = 174), 2700))
        }
    }

    @Test fun lowContrastWithoutReadableEdgesMetersTheCenterButNeverShoots() {
        val gate = AutoShutter()
        val frame = IntArray(w * h) { 75 + (it % w) / 8 }
        val unseen = ReceiptDetector.Observation(null, false, false)
        for (t in 0L..900L step 150) {
            assertNotEquals(State.CAPTURE, gate.update(frame, w, h, unseen, t))
            gate.focus?.result = FocusResult.SUCCESS
        }
        assertEquals(FocusTarget(.5f, .5f), gate.focus?.target)
        assertEquals(State.CAPTURE, capture(gate, image(), 1050))
    }

    @Test fun blurredPrintCanComeIntoFocusWithoutRepositioning() {
        val gate = AutoShutter()
        val sharp = image()
        val blurred = IntArray(sharp.size) { i ->
            if (i % w !in 5 until w - 5) sharp[i]
            else (i - 5..i + 5).sumOf { sharp[it] } / 11
        }
        assertEquals(State.SEARCHING, feed(gate, blurred, 0))
        assertTrue(detector.paperVisible)
        assertEquals(State.CAPTURE, capture(gate, sharp, 150))
    }

    @Test fun afterConfirmationNewPrintTriggersWithoutAnyEmptyFrame() {
        val first = AutoShutter()
        val original = image()
        assertEquals(State.CAPTURE, capture(first, original, 0))
        val next = AutoShutter(requireNotNull(first.captured))
        for (t in 3000L..6000L step 500L) assertEquals(State.WAITING, feed(next, original, t))
        val changed = original.copyOf()
        for (y in 90..115) for (x in 98..186) changed[y * w + x] = if (x % 8 < 4) 35 else 225
        assertEquals(State.CAPTURE, capture(next, changed, 6200))
    }

    @Test fun brightBackgroundAndSlowFramesCannotPermanentlyLockTheCamera() {
        val first = AutoShutter()
        assertEquals(State.CAPTURE, capture(first, image(), 0))
        val next = AutoShutter(requireNotNull(first.captured))
        val table = image(print = false)
        for (t in 3000L..8000L step 1000L) {
            assertEquals(State.SEARCHING, feed(next, table, t))
            assertTrue(detector.paperVisible)
        }
        assertEquals(State.CAPTURE, capture(next, image(left = 110), 9000))
    }

    @Test fun nextSheetCannotFireDuringMovementClippingOrLossOfFocus() {
        val gate = AutoShutter(PreviewSample(image(), w))
        for ((i, frame) in listOf(image(), image(left = 104), image(top = -20),
            image(print = false), image(paper = 162), image(print = false, tilt = 7)).withIndex()) {
            for (j in 0..5) {
                val time = (6L * i + j) * 200
                val current = if (i == 1) image(left = if (j % 2 == 0) 48 else 102) else frame
                assertNotEquals(State.CAPTURE, feed(gate, current, time))
                gate.focus?.result = FocusResult.SUCCESS
            }
        }
    }

    @Test fun singleMissingFrameAndCameraPauseDoNotUnlockSavedReceipt() {
        val gate = AutoShutter(PreviewSample(image(), w))
        val empty = IntArray(w * h) { 70 }
        assertEquals(State.SEARCHING, feed(gate, empty, 0))
        assertEquals(State.WAITING, feed(gate, image(), 150))
        assertEquals(State.SEARCHING, feed(gate, empty, 300))
        assertEquals(State.SEARCHING, feed(gate, empty, 3000))
        assertEquals(State.REMOVED, feed(gate, empty, 3150))
    }

    @Test fun batchCapturesOncePerSheetEvenWhenReplacementLooksIdentical() {
        val sheet = image()
        val empty = IntArray(w * h) { 65 }
        var gate = AutoShutter()
        var shots = 0
        var time = 0L
        repeat(3) { index ->
            repeat(15) {
                time += 150
                val state = feed(gate, sheet, time)
                if (state == State.FOCUSING) gate.focus?.result = FocusResult.UNSUPPORTED
                if (state == State.CAPTURE) {
                    shots++
                    gate = AutoShutter(requireNotNull(gate.captured))
                }
            }
            assertEquals(index + 1, shots)
            assertEquals(State.SEARCHING, feed(gate, empty, time + 150))
            assertEquals(State.REMOVED, feed(gate, empty, time + 300))
            gate = AutoShutter()
            time += 300
            repeat(24) {
                time += 150
                assertEquals(State.SEARCHING, feed(gate, empty, time))
            }
        }
    }

    @Test fun readsOnlyVisibleLuminanceWithPaddingAndPixelStride() {
        val plane = ByteBuffer.allocate(100)
        plane.position(3)
        plane.put(21, 255.toByte()).put(25, 16).put(53, 98).put(57, 0)
        val data = IntArray(4)
        readLuma(plane, 16, 2, 1, 1, 2, 2, 2, data)
        assertArrayEquals(intArrayOf(255, 16, 98, 0), data)
        assertEquals(3, plane.position())
    }

    @Test fun staleFocusAndCallbacksFromAnotherSheetCannotArmCapture() {
        val gate = AutoShutter()
        for (t in 0L..450L step 150L) feed(gate, image(), t)
        val old = requireNotNull(gate.focus)
        assertEquals(State.STEADY, feed(gate, image(left = 45), 600))
        old.result = FocusResult.SUCCESS
        for (t in 750L..1050L step 150L) feed(gate, image(left = 45), t)
        assertNotSame(old, gate.focus)
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1200))
        val missed = requireNotNull(gate.focus)
        missed.result = FocusResult.FAILED
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1350))
        val retry = requireNotNull(gate.focus)
        assertEquals(FocusPass.RETRY, retry.pass)
        assertNotEquals(missed.target, retry.target)
        missed.result = FocusResult.SUCCESS
        assertEquals(State.FOCUSING, feed(gate, image(left = 45), 1500))
        assertNull(gate.captured)
        retry.result = FocusResult.SUCCESS
        for (t in 1650L..1800L step 150) assertEquals(State.EXPOSURE, feed(gate, image(left = 45), t))
        assertEquals(State.CAPTURE, feed(gate, image(left = 45), 1950))
    }

    @Test fun missingOrNegativeFocusCallbacksRecoverWithoutTouch() {
        val frame = image()
        for (failure in listOf(null, FocusResult.FAILED)) {
            val gate = AutoShutter()
            val passes = mutableListOf<FocusPass>()
            val states = mutableListOf<State>()
            for (i in 0..40) {
                states.add(feed(gate, frame, i * 150L))
                gate.focus?.let { request ->
                    if (passes.lastOrNull() != request.pass) passes.add(request.pass)
                    if (request.pass != FocusPass.CONTINUOUS) request.result = failure
                }
            }
            assertEquals(listOf(FocusPass.TEXT, FocusPass.RETRY, FocusPass.CONTINUOUS), passes)
            assertEquals(1, states.count { it == State.CAPTURE })
            assertEquals(2, states.count { it == State.EXPOSURE })
        }
    }

    @Test fun motionDuringContinuousFocusCancelsCapture() {
        val gate = AutoShutter()
        for (t in 0L..750L step 150) {
            feed(gate, image(), t)
            gate.focus?.result = FocusResult.FAILED
        }
        assertEquals(FocusPass.CONTINUOUS, gate.focus?.pass)
        assertEquals(State.STEADY, feed(gate, image(left = 50), 900))
        assertNull(gate.focus)
        assertNull(gate.captured)
        assertEquals(State.CAPTURE, capture(gate, image(left = 35), 1050))
    }

    @Test fun stableLightIsRequiredAfterMetering() {
        val gate = AutoShutter()
        for (t in 0L..450L step 150L) feed(gate, image(), t)
        gate.focus!!.result = FocusResult.UNSUPPORTED
        for (i in 0..8) assertNotEquals(State.CAPTURE,
            feed(gate, image(paper = if (i % 2 == 0) 220 else 208), 600L + 150L * i))
        assertEquals(State.EXPOSURE, feed(gate, image(paper = 220), 1950))
        assertEquals(State.CAPTURE, feed(gate, image(paper = 220), 2100))
    }

    @Test fun smallNarrowSlipsUseThePaperCenterEvenWhenOffAxis() {
        val box = ReceiptDetector.Paper(80, 90, 132, 198)
        assertTrue(box.centerFocus(w, h))
        assertEquals(FocusTarget(106f / w, 144f / h), FocusTarget.locate(image(), w, h, box))
        assertFalse(ReceiptDetector.Paper(0, 0, w, h).centerFocus(w, h))
        assertFalse(ReceiptDetector.Paper(60, 25, 150, 455).centerFocus(w, h))
    }

    @Test fun focusesOnPrintAndRotatesCoordinates() {
        val p = FocusTarget.locate(image(), w, h, ReceiptDetector.Paper(75, 36, 285, 444))
        assertTrue(p.x * w in 90f..177f || p.x * w in 223f..267f)
        assertEquals(FocusTarget(1f - p.y, p.x), p.rotated(90))
        assertEquals(FocusTarget(1f - p.x, 1f - p.y), p.rotated(180))
        assertEquals(FocusTarget(p.y, 1f - p.x), p.rotated(270))
    }
}
