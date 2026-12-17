package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.junit.Assert.*
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat

class TextSampleTest {
    private fun receipt(): Bitmap {
        val source = createBitmap(960, 1920)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(205, 223, 231))
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(32, 32, 32)
            typeface = Typeface.MONOSPACE
            textSize = 46f
        }
        for (row in 100..1800 step 80) {
            canvas.drawText("TEST ITEM $row", 86f, row.toFloat(), ink)
            canvas.drawText("1.99", 725f, row.toFloat(), ink)
        }
        return source
    }

    @Test fun cachedAnalysisPreservesPixelsScoreAndRecognition() {
        assertTrue(OpenCvRuntime.available)
        val source = receipt()
        val reference = automaticScan(source.copy(Bitmap.Config.ARGB_8888, false), checkFrame = false)
        val scan = automaticScan(source, checkFrame = false, retainAnalysis = true)
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            assertNull(reference.analysis)
            assertEquals(Quality.CLEAR, scan.quality)
            assertEquals(reference.score, scan.score, 0.0)
            val cached = requireNotNull(scan.analysis)
            assertEquals(1700, cached.color.height)
            val matrix = cached.gray()
            assertSame(matrix, cached.gray())
            val expected = requireNotNull(readAutomatic(reference.image, client))
            assertEquals(expected, readAutomatic(scan, client))
            assertNull(scan.analysis)
            assertTrue(matrix.empty())
            assertTrue(cached.color.isRecycled)
            assertTrue(reference.image.sameAs(scan.image))
        } finally {
            client.close()
            scan.release()
            reference.release()
        }
    }

    @Test fun sidewaysPrintCanBeReadAfterReducingAndRotatingTheOcrCopy() {
        assertTrue(OpenCvRuntime.available)
        val source = receipt()
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            TextSample(source).use { sample ->
                sample.rotated(270).use { sideways ->
                    val quick = sideways.reduced()
                    quick.use {
                        assertEquals(1200, it.color.width)
                        assertEquals(600, it.color.height)
                    }
                    assertTrue(quick.color.isRecycled)
                    assertNotNull(readAutomatic(sideways.color, client))
                    assertFalse(sideways.color.isRecycled)
                }
                assertEquals(1700, sample.color.height)
            }
            assertFalse(source.isRecycled)
        } finally {
            source.recycle()
            client.close()
        }
    }

    @Test fun boundedReadPreservesOriginalAndSharesTheVerifiedCrop() {
        val page = receipt()
        val frame = createBitmap(2100, 2200)
        Canvas(frame).apply {
            drawColor(Color.DKGRAY)
            drawBitmap(page, 570f, 140f, null)
        }
        page.recycle()
        val scan = Scan(frame, Quality.CLEAR, true)
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val log = CameraDebugLog(1) { 0 }
        try {
            val box = requireNotNull(scan.crop)
            assertNotNull(readAutomatic(scan, client, log))
            assertTrue(log.export(), log.export().contains("region=true"))
            assertNull(scan.recognizedArea)
            assertEquals(0, scan.readAngle)
            assertSame(box, scan.crop)
            assertFalse(frame.isRecycled)
        } finally {
            scan.release()
            client.close()
        }
    }

    @Test fun abandonedFrameReleasesBothBuffersWithoutOcr() {
        assertTrue(OpenCvRuntime.available)
        val scan = automaticScan(receipt(), checkFrame = false, retainAnalysis = true)
        val cached = requireNotNull(scan.analysis)
        val matrix = cached.gray()
        assertNotNull(scan.detail)
        scan.release()
        assertNull(scan.detail)
        assertNull(scan.analysis)
        assertTrue(matrix.empty())
        assertTrue(cached.color.isRecycled)
        assertTrue(scan.image.isRecycled)
    }

    @Test fun rotationUsesMatchingGrayscaleAndKeepsBorrowedBitmap() {
        assertTrue(OpenCvRuntime.available)
        val original = createBitmap(96, 63)
        original.eraseColor(Color.rgb(205, 223, 231))
        Canvas(original).drawRect(10f, 20f, 50f, 45f, Paint().apply { color = Color.BLUE })
        val expected = Mat()
        try {
            TextSample(original).use { sample ->
                assertSame(original, sample.color)
                for (angle in listOf(90, 270)) {
                    val direction = if (angle == 90) Core.ROTATE_90_CLOCKWISE else Core.ROTATE_90_COUNTERCLOCKWISE
                    Core.rotate(sample.gray(), expected, direction)
                    sample.rotated(angle).use { rotated ->
                        assertEquals(0.0, Core.norm(expected, rotated.gray(), Core.NORM_INF), 0.0)
                    }
                }
            }
            assertFalse(original.isRecycled)
        } finally {
            original.recycle()
            expected.release()
        }
    }
}
