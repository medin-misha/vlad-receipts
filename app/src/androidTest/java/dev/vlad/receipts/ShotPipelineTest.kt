package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ShotPipelineTest {
    private fun scan(score: Double) = Scan(createBitmap(16, 16), Quality.CLEAR, true, score)
    private fun frame(id: Int) = ByteBuffer.wrap(byteArrayOf(id.toByte()))

    @Test fun realJpegsMatchTheSequentialDecoderPixelForPixel() = runBlocking {
        fun jpeg(ink: Int): ByteArray {
            val bitmap = createBitmap(720, 1280)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.DKGRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawRect(110f, 64f, 610f, 1216f, paint)
            paint.color = ink
            paint.textSize = 32f
            for (y in 140..1180 step 48) {
                canvas.drawText("TEST ITEM $y", 140f, y.toFloat(), paint)
                canvas.drawText("7.50", 500f, y.toFloat(), paint)
            }
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
            bitmap.recycle()
            return out.toByteArray()
        }
        val pair = listOf(jpeg(Color.GRAY), jpeg(Color.BLACK))
        val reference = bestShot(pair) { Scan.decode(ImageDecoder.createSource(ByteBuffer.wrap(it)), true, true) }
        val pipeline = ShotPipeline(this)
        for (jpeg in pair) {
            // The camera's completed stream can have spare capacity after the last byte.
            pipeline.offer(ByteBuffer.wrap(jpeg.copyOf(jpeg.size + 500), 0, jpeg.size).slice())
        }
        val actual = pipeline.finish()
        try {
            assertEquals(reference.quality, actual.quality)
            assertEquals(reference.score, actual.score, 1e-8)
            assertTrue(reference.image.sameAs(actual.image))
        } finally {
            actual.release()
            reference.release()
        }
    }

    @Test fun startsBeforeTheSecondPhotoAndKeepsExposureOrderOnTies() = runBlocking {
        val first = scan(75.0)
        val second = scan(75.0)
        val started = CompletableDeferred<Unit>()
        val order = mutableListOf<Int>()
        val pipeline = ShotPipeline(this) { bytes ->
            val id = bytes.get().toInt()
            order.add(id)
            if (id == 1) {
                started.complete(Unit)
                first
            } else second
        }
        pipeline.offer(frame(1))
        withTimeout(5000) { started.await() }
        pipeline.offer(frame(2))
        val winner = pipeline.finish()
        assertEquals(listOf(1, 2), order)
        assertSame(first, winner)
        assertTrue(second.image.isRecycled)
        assertFalse(winner.image.isRecycled)
        winner.release()
    }

    @Test fun decodeFailureDoesNotDiscardTheOtherExposure() = runBlocking {
        for (bad in 1..2) {
            val good = scan(67.0)
            val pipeline = ShotPipeline(this) { bytes ->
                if (bytes.get().toInt() == bad) error("Damaged JPEG")
                good
            }
            pipeline.offer(frame(1))
            pipeline.offer(frame(2))
            assertSame(good, pipeline.finish())
            good.release()
        }
        val empty = ShotPipeline(this) { error("Unexpected frame") }
        assertTrue(runCatching { empty.finish() }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun timeoutReleasesTheFirstScanAndIgnoresLateCallbacks() = runBlocking {
        val first = scan(70.0)
        val started = CompletableDeferred<Unit>()
        var calls = 0
        coroutineScope {
            val pipeline = ShotPipeline(this) {
                calls++
                started.complete(Unit)
                first
            }
            pipeline.offer(frame(1))
            withTimeout(5000) { started.await() }
            pipeline.cancel()
            pipeline.offer(frame(2))
        }
        assertTrue(first.image.isRecycled)
        assertEquals(1, calls)
    }
}
