package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.random.Random

class ScanPipelineTest {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(32, 32, 32)
        typeface = Typeface.MONOSPACE
        textSize = 26f
    }

    private fun roll(height: Int): Bitmap {
        val page = createBitmap(480, height)
        val canvas = Canvas(page)
        canvas.drawColor(Color.rgb(228, 228, 228))
        val random = Random(2471)
        for (row in 40 until height step 40) {
            val item = "Item " + random.nextInt(100000, 999999)
            canvas.drawText(item, 42f, row.toFloat(), ink)
            canvas.drawText(random.nextInt(10, 99).toString() + ".99", 350f, row.toFloat(), ink)
        }
        return page
    }

    @Test fun blueReceiptWithNoFocusCallbackAndAnUnstableBoundary() {
        assertTrue(OpenCvRuntime.available)
        val source = createBitmap(960, 1920)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(48, 48, 52))
        val paper = Paint().apply { color = Color.rgb(191, 212, 222) }
        canvas.drawRect(210f, 450f, 750f, 1380f, paper)
        canvas.drawText("TEST MARKET", 270f, 518f, ink)
        for (i in 1..13) {
            canvas.drawText("Sample item $i", 262f, 540f + i * 48f, ink)
            canvas.drawText("1.00", 620f, 540f + i * 48f, ink)
        }
        canvas.drawText("TOTAL             13.00", 262f, 1280f, ink)
        val preview = source.scale(320, 640)
        val original = preview.luma()
        val random = Random(21)
        val shutter = AutoShutter()
        val detector = ReceiptDetector()
        val passes = mutableSetOf<FocusPass>()
        for (i in 0..40) {
            val gray = IntArray(original.size) { original[it] + random.nextInt(-6, 7) }
            val seen = detector.observe(gray, 320, 640)
            val box = requireNotNull(seen.box)
            val jitter = if (i % 2 == 0) 7 else 0
            val state = shutter.update(gray, 320, 640, seen.copy(box = box.copy(bottom = box.bottom + jitter)), 160L * i)
            shutter.focus?.let { passes.add(it.pass) }
            if (state == AutoShutter.State.CAPTURE) break
        }
        assertEquals(setOf(FocusPass.TEXT, FocusPass.RETRY, FocusPass.CONTINUOUS), passes)
        assertNotNull(shutter.captured)
        val scan = automaticScan(source)
        assertEquals(Quality.CLEAR, scan.quality)
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            assertNotNull(readAutomatic(scan.image, client))
        } finally {
            client.close()
            scan.image.recycle()
            preview.recycle()
        }
    }

    @Test fun matchingSectionsJoinOnceWithoutDuplicatingRows() {
        val full = roll(1200)
        val parts = LongReceipt()
        assertTrue(parts.append(Bitmap.createBitmap(full, 0, 0, 480, 720)))
        assertFalse(parts.append(Bitmap.createBitmap(full, 0, 0, 480, 720)))
        assertEquals(1, parts.count)
        assertTrue(parts.append(Bitmap.createBitmap(full, 0, 480, 480, 720)))
        val result = checkNotNull(parts.finish())
        assertEquals(1200, result.height)
        assertTrue(result.sameAs(full))
        assertEquals(0, parts.count)
        result.recycle()
        full.recycle()
    }

    @Test fun unambiguousComplementaryFocusCombinesButChangedTextDoesNot() {
        assertTrue(OpenCvRuntime.available)
        val sharp = roll(1280)
        val region = Mat()
        val blurred = createBitmap(480, 1280)
        try {
            Utils.bitmapToMat(sharp, region)
            Imgproc.GaussianBlur(region, region, Size(7.0, 7.0), 1.0)
            Utils.matToBitmap(region, blurred)
        } finally {
            region.release()
        }
        val first = sharp.copy(Bitmap.Config.ARGB_8888, true)
        val second = sharp.copy(Bitmap.Config.ARGB_8888, true)
        val lower = android.graphics.Rect(0, 660, 480, 1280)
        val upper = android.graphics.Rect(0, 0, 480, 620)
        Canvas(first).drawBitmap(blurred, lower, lower, null)
        Canvas(second).drawBitmap(blurred, upper, upper, null)
        assertNull(stackFocus(sharp, sharp.copy(Bitmap.Config.ARGB_8888, true)))
        val result = checkNotNull(stackFocus(first, second))
        assertTrue(result.sameAs(sharp))
        Canvas(second).drawText("9", 310f, 1040f, ink)
        assertNull(stackFocus(first, second))
        for (bitmap in listOf(sharp, blurred, first, second, result)) bitmap.recycle()
    }

    @Test fun threeFocusPlanesAlignWithoutChangingRowsOrAcceptingNewDigits() {
        assertTrue(OpenCvRuntime.available)
        val sharp = roll(1200)
        val blurred = createBitmap(480, 1200)
        val mat = Mat()
        try {
            Utils.bitmapToMat(sharp, mat)
            Imgproc.GaussianBlur(mat, mat, Size(7.0, 7.0), 1.0)
            Utils.matToBitmap(mat, blurred)
        } finally {
            mat.release()
        }
        fun plane(index: Int): Bitmap {
            val photo = blurred.copy(Bitmap.Config.ARGB_8888, true)
            val area = android.graphics.Rect(0, index * 400 + 4, 480, (index + 1) * 400 + 4)
            area.bottom = minOf(1200, area.bottom)
            Canvas(photo).drawBitmap(sharp, area, area, null)
            return photo
        }
        val first = plane(0)
        val middle = plane(1)
        val last = plane(2)
        val moved = createBitmap(480, 1200)
        Canvas(moved).apply {
            drawColor(Color.rgb(228, 228, 228))
            drawBitmap(middle, 3f, -2f, null)
        }
        // The narrow roll occupies less than a quarter of the image width.
        fun onTable(page: Bitmap) = createBitmap(2048, 1300).also {
            Canvas(it).apply {
                drawColor(Color.DKGRAY)
                drawBitmap(page, 600f, 50f, null)
            }
        }
        val wide = onTable(first)
        val donor = onTable(middle)
        val late = checkNotNull(sharperBands(wide, donor, detected = ReceiptDetector.Paper(600, 50, 1080, 1250)))
        val restored = Bitmap.createBitmap(late, 600, 550, 480, 200)
        val expected = Bitmap.createBitmap(sharp, 0, 500, 480, 200)
        assertTrue(restored.sameAs(expected))
        for (bitmap in listOf(wide, donor, late, restored, expected)) bitmap.recycle()
        val pair = checkNotNull(sharperBands(first, moved))
        val result = checkNotNull(sharperBands(pair, last))
        assertTrue(result.sameAs(sharp))
        Canvas(last).drawText("9", 310f, 1040f, ink)
        assertNull(sharperBands(pair, last))
        for (bitmap in listOf(sharp, blurred, first, middle, last, moved, pair, result)) bitmap.recycle()
    }

    @Test fun threeFocusAreasFollowTheReceiptThroughRotationAndRejectChangedPrint() {
        assertTrue(OpenCvRuntime.available)
        val page = roll(1800)
        val blurred = createBitmap(480, 1800)
        val mat = Mat()
        try {
            Utils.bitmapToMat(page, mat)
            Imgproc.GaussianBlur(mat, mat, Size(7.0, 7.0), 1.0)
            Utils.matToBitmap(mat, blurred)
        } finally {
            mat.release()
        }
        val box = ReceiptDetector.Paper(100, 120, 580, 1920)
        val sweep = checkNotNull(FocusSweep.plan(IntArray(800 * 2000), 800, 2000, box))
        assertEquals(3, sweep.targets.size)
        for (rotation in listOf(0, 90)) {
            val plan = sweep.rotated(rotation)
            fun plane(index: Int): Bitmap {
                val photo = createBitmap(800, 2000)
                Canvas(photo).apply {
                    drawColor(Color.DKGRAY)
                    translate(100f, 120f)
                    drawBitmap(blurred, 0f, 0f, null)
                    val area = if (index < 0) android.graphics.Rect(0, 0, 480, 1800)
                        else android.graphics.Rect(0, index * 600 + 4, 480, minOf(1800, (index + 1) * 600 + 4))
                    drawBitmap(page, area, area, null)
                    if (index == -2) drawText("9", 310f, 1440f, ink)
                }
                if (rotation == 0) return photo
                val rotated = Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height,
                    android.graphics.Matrix().apply { setRotate(90f) }, false)
                photo.recycle()
                return rotated
            }
            val first = plane(0)
            val changed = plane(-2)
            assertNull(sharperBands(first, changed, plan))
            changed.recycle()
            val photos = listOf(first, plane(1), plane(2))
            val sharp = plane(-1)
            kotlinx.coroutines.runBlocking {
                val pipeline = ShotPipeline(this, plan, fullDecode = {
                    Scan(photos[it.get(0).toInt()], Quality.BLURRY, true)
                })
                photos.indices.forEach { pipeline.offer(java.nio.ByteBuffer.wrap(byteArrayOf(it.toByte()))) }
                val result = pipeline.finish()
                try {
                    assertEquals(Quality.CLEAR, result.quality)
                    assertTrue(result.image.sameAs(sharp))
                    assertTrue(photos.all { it.isRecycled })
                } finally {
                    result.release()
                    sharp.recycle()
                }
            }
        }
        page.recycle()
        blurred.recycle()
    }

    @Test fun sharpPrintedRollAlsoPlansThreeAreasWhenDetectedOnFirstPhoto() {
        val page = roll(1760)
        val frame = createBitmap(800, 2000)
        Canvas(frame).apply {
            drawColor(Color.DKGRAY)
            drawBitmap(page, 100f, 120f, null)
        }
        page.recycle()
        val box = ReceiptDetector.Paper(100, 120, 580, 1880)
        val sweep = checkNotNull(FocusSweep.plan(frame.luma(), 800, 2000, box))
        val scan = automaticScan(frame, sweep = sweep)
        try {
            assertEquals(Quality.CLEAR, scan.quality)
            assertTrue("score=${scan.score} outline=${scan.outline}", scan.sharpRoll)
            assertFalse(automaticScan(frame, checkFrame = false, sweep = sweep).sharpRoll)
            val late = automaticScan(frame, retainAnalysis = true)
            late.takeAnalysis()?.close()
            assertEquals(3, late.lateSweep?.targets?.size)
        } finally {
            scan.release()
        }
    }

    @Test fun compositeMustPassTheEndCheckEvenWithoutRedetectingPaper() {
        assertTrue(OpenCvRuntime.available)
        val frame = createBitmap(480, 1080)
        val box = ReceiptDetector.Paper(110, 80, 310, 980)
        val page = roll(900).scale(200, 900)
        val canvas = Canvas(frame)
        canvas.drawColor(Color.DKGRAY)
        canvas.drawBitmap(page, 110f, 80f, null)
        val plan = checkNotNull(FocusSweep.plan(frame.luma(), 480, 1080, box))
        val header = Bitmap.createBitmap(page, 0, 0, 200, 190)
        val mat = Mat()
        try {
            Utils.bitmapToMat(header, mat)
            Imgproc.GaussianBlur(mat, mat, Size(9.0, 9.0), 1.6)
            Utils.matToBitmap(mat, header)
            canvas.drawBitmap(header, 110f, 80f, null)
            assertEquals(Quality.CLEAR, Sharpness.check(frame.luma(), 480, 1080))
            assertEquals(Quality.BLURRY, automaticScan(frame, checkFrame = false, sweep = plan).quality)
        } finally {
            mat.release()
            header.recycle()
            frame.recycle()
            page.recycle()
        }
    }

    @Test fun automaticScanKeepsFullFrameForLocalOcr() {
        assertTrue(OpenCvRuntime.available)
        val source = createBitmap(720, 1440)
        val canvas = Canvas(source)
        canvas.drawColor(Color.DKGRAY)
        val page = roll(1200)
        canvas.drawBitmap(page, 120f, 120f, null)
        val sample = source.luma()
        assertNotNull(ReceiptDetector().find(sample, 720, 1440))
        val scan = automaticScan(source)
        assertEquals(Quality.CLEAR, scan.quality)
        assertSame(source, scan.image)
        assertEquals(Color.DKGRAY, scan.image.getPixel(0, 0))
        assertEquals(page.getPixel(0, 385), scan.image.getPixel(120, 505))
        val cropped = scan.image.cropReceipt()
        assertTrue(cropped.width in 490..520 && cropped.height in 1210..1240)
        cropped.recycle()
        assertFalse(scan.image.isRecycled)
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            assertNotNull(readAutomatic(scan.image, client))
        } finally {
            client.close()
            scan.image.recycle()
            page.recycle()
        }
    }

    @Test fun rejectedOrLowerScoringShotsAreReleased() {
        val frames = listOf(byteArrayOf(0), byteArrayOf(1))
        val first = Scan(roll(720), Quality.CLEAR, true, 55.0)
        val second = Scan(roll(720), Quality.CLEAR, true, 72.0)
        val winner = bestShot(frames) { if (it === frames.first()) first else second }
        assertSame(second, winner)
        assertTrue(first.image.isRecycled)
        val blurry = Scan(roll(720), Quality.BLURRY, true, 80.0)
        assertSame(winner, bestShot(frames) { if (it === frames.first()) blurry else winner })
        assertTrue(blurry.image.isRecycled)
        assertFalse(winner.image.isRecycled)
        winner.image.recycle()
    }

    @Test fun incompleteSheetCanOnlyPassInSectionMode() {
        assertTrue(OpenCvRuntime.available)
        val source = createBitmap(720, 1200)
        val page = roll(1200)
        Canvas(source).apply {
            drawColor(Color.DKGRAY)
            drawBitmap(page, 120f, 0f, null)
        }
        val gray = source.luma()
        assertTrue(ReceiptDetector().section(gray, 720, 1200).printed)
        assertEquals(Quality.CLIPPED, automaticScan(source).quality)
        assertEquals(Quality.CLEAR, automaticScan(source, checkFrame = false).quality)
        source.recycle()
        page.recycle()
    }

    @Test fun nativeMotionTracksPrintedText() {
        assertTrue(OpenCvRuntime.available)
        val frame = roll(720)
        val pixels = frame.luma()
        val box = ReceiptDetector.Paper(0, 0, 480, 720)
        val motion = ReceiptMotion()
        assertFalse(motion.steady(pixels, 480, 720, box))
        assertTrue(motion.steady(pixels, 480, 720, box))
        val slight = IntArray(pixels.size) { pixels[(it + 2) % pixels.size] }
        assertTrue(motion.steady(slight, 480, 720, box))
        val drift = IntArray(pixels.size) { pixels[(it + 4) % pixels.size] }
        assertFalse(motion.steady(drift, 480, 720, box))
        assertTrue(motion.steady(drift, 480, 720, box))
        assertTrue(motion.steady(drift, 480, 720, box.copy(top = 2)))
        motion.reset()
        assertFalse(motion.steady(pixels, 480, 720, box))
        val moved = IntArray(pixels.size) { pixels[(it + 6) % pixels.size] }
        assertFalse(motion.steady(moved, 480, 720, box))
        frame.recycle()
    }
}
