package dev.vlad.receipts

import android.os.SystemClock
import android.util.Log
import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class ReceiptSegmentationTest {
    @Test fun bundledNetworkFindsSmallReceiptInBothSensorOrientations() {
        val w = 640
        val h = 960
        val frame = IntArray(w * h) {
            val x = it % w - 280
            val y = it / w - 435
            when {
                x !in 0..79 || y !in 0..89 -> 72
                x in 8..70 && y in 8..81 && y % 12 < 5 && x % 6 < 3 -> 38
                else -> 220
            }
        }
        val rotated = IntArray(frame.size) { frame[(h - 1 - it % h) * w + it / h] }
        for ((gray, width) in listOf(frame to w, rotated to h)) {
            val height = gray.size / width
            val expected = if (width == w) Paper(280, 435, 360, 525) else Paper(435, 280, 525, 360)
            val box = requireNotNull(ReceiptSegmentation.find(gray, width, height))
            assertEquals(expected.left.toDouble(), box.left.toDouble(), 14.0)
            assertEquals(expected.right.toDouble(), box.right.toDouble(), 14.0)
            assertEquals(expected.top.toDouble(), box.top.toDouble(), 14.0)
            assertEquals(expected.bottom.toDouble(), box.bottom.toDouble(), 14.0)
            assertFalse(ReceiptDetector().observe(gray, width, height).printed)
            val detector = CameraDetector()
            val detected = detector.observe(gray, width, height)
            assertTrue(detected.printed)
            assertEquals(expected, detected.box)
            val camera = AutoZoom(1f, 4f)
            fun zoom(t: Long) = camera.update(detected, gray, width, height, t) { detector.zoomHint }
            assertNull(zoom(0))
            assertEquals(2.5f, zoom(180))
        }
        assertNull(ReceiptSegmentation.find(IntArray(w * h) { 82 }, w, h))
        val start = SystemClock.elapsedRealtime()
        repeat(20) { assertNotNull(ReceiptSegmentation.find(frame, w, h)) }
        Log.i("ReceiptModelTest", "Mean inference ${(SystemClock.elapsedRealtime() - start) / 20.0} ms")
    }
}
