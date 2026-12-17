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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ShotPipelineTest {
    private fun scan(score: Double) = Scan(createBitmap(16, 16), Quality.CLEAR, true, score)
    private fun frame(id: Int) = ByteBuffer.wrap(byteArrayOf(id.toByte()))

    private fun CoroutineScope.fakePipeline(decode: (ByteBuffer) -> Scan) =
        ShotPipeline(this, fullDecode = decode)

    @Test fun ordinaryReceiptNeverRequestsASecondShotBasedOnQualityAlone() = runBlocking {
        for (first in listOf(scan(70.0), scan(0.0), scan(80.0).copy(quality = Quality.BLURRY))) {
            val pipeline = fakePipeline { first }
            assertNull(withTimeout(5000) { pipeline.assessFirst(frame(1)) })
            assertSame(first, pipeline.finish())
            first.release()
        }
    }

    @Test fun lateLongRollDetectionRequestsOneFocusPointAndKeepsBestOriginal() = runBlocking {
        val target = FocusTarget(.3f, .8f)
        val scans = listOf(scan(50.0), scan(65.0))
        scans.first().refocus = target
        val pipeline = fakePipeline { scans[it.get(0).toInt()] }
        assertEquals(target, withTimeout(5000) { pipeline.assessFirst(frame(0)) })
        pipeline.offer(frame(1))
        val best = pipeline.finish()
        assertSame(scans[1], best)
        assertFalse(best.image.isRecycled)
        assertTrue(scans[0].image.isRecycled)
        best.release()
    }

    private fun plannedPair() = checkNotNull(FocusSweep.plan(IntArray(360 * 720), 360, 720,
        ReceiptDetector.Paper(100, 60, 260, 660)))

    @Test fun confirmedFirstRollStopsPendingAutofocusButUncertainRollStillShoots() = runBlocking {
        for (sharp in listOf(true, false)) {
            val first = scan(70.0).apply { sharpRoll = sharp }
            val pipeline = ShotPipeline(this, plannedPair(), fullDecode = { first })
            val decision = withTimeout(5000) {
                pipeline.focusNext {
                    pipeline.offer(frame(0))
                    if (sharp) kotlinx.coroutines.awaitCancellation()
                    FocusResult.SUCCESS
                }
            }
            if (sharp) assertNull(decision) else assertEquals(FocusResult.SUCCESS, decision)
            assertSame(first, pipeline.finish())
            first.release()
        }
    }

    @Test fun sessionLogIncludesQualityEvenOnRejectedFrames() = runBlocking {
        val log = CameraDebugLog(1) { 0 }
        val first = scan(15.0).copy(quality = Quality.BLURRY).apply { blurSource = "roll end" }
        val pipeline = ShotPipeline(this, debug = log, fullDecode = { first })
        pipeline.offer(frame(1))
        pipeline.finish().release()
        val events = log.export()
        assertTrue(events.contains("JPEG decode + quality"))
        assertTrue(events.contains("result=BLURRY"))
        assertTrue(events.contains("blur=roll end"))
    }

    @Test fun delayedFirstResultDoesNotBlockTheFocusedSecondCamera() = runBlocking {
        val pipeline = ShotPipeline(this, plannedPair())
        try {
            assertEquals(FocusResult.SUCCESS, withTimeout(2000) {
                pipeline.focusNext { FocusResult.SUCCESS }
            })
        } finally {
            pipeline.cancel()
        }
    }

    @Test fun bothHalvesDecodeOnceAndTheFirstStartsBeforeTheSecondShot() = runBlocking {
        val sweep = plannedPair()
        assertEquals(2, sweep.targets.size)
        val shots = List(sweep.targets.size) { scan(60.0 + it) }
        val started = CompletableDeferred<Unit>()
        val decoded = mutableListOf<Int>()
        val pipeline = ShotPipeline(this, sweep, fullDecode = {
            val index = it.get(0).toInt()
            decoded.add(index)
            started.complete(Unit)
            shots[index]
        })
        pipeline.offer(frame(0))
        withTimeout(5000) { started.await() }
        pipeline.offer(frame(1))
        val selected = pipeline.finish()
        assertSame(shots.last(), selected)
        assertEquals(listOf(0, 1), decoded)
        assertTrue(shots.first().image.isRecycled)
        assertFalse(selected.image.isRecycled)
        selected.release()
    }

    @Test fun failedOrMissingHalfKeepsTheUsableFullFrame() = runBlocking {
        for (bad in 0..3) {
            val good = scan(75.0)
            val pipeline = ShotPipeline(this, plannedPair(), fullDecode = {
                val index = it.get(0).toInt()
                if (index == bad) error("Damaged JPEG")
                if (bad == 3 && index == 1) throw OutOfMemoryError("Second bitmap")
                good
            })
            pipeline.offer(frame(0))
            if (bad != 2) pipeline.offer(frame(1))
            assertSame(good, pipeline.finish())
            assertFalse(good.image.isRecycled)
            good.release()
        }
    }

    @Test fun cancellingBeforeThePairClosesReleasesBothOriginals() = runBlocking {
        val shots = listOf(scan(62.0), scan(72.0))
        val decoded = CompletableDeferred<Unit>()
        coroutineScope {
            val pipeline = ShotPipeline(this, plannedPair(), fullDecode = {
                val index = it.get(0).toInt()
                if (index == 1) decoded.complete(Unit)
                shots[index]
            })
            pipeline.offer(frame(0))
            pipeline.offer(frame(1))
            withTimeout(5000) { decoded.await() }
            pipeline.cancel()
        }
        assertTrue(shots.all { it.image.isRecycled })
    }

    @Test fun cancellationDuringAssessmentDiscardsTheDecisionAndTheBitmap() = runBlocking {
        val first = scan(0.0)
        val decoding = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var called = false
        coroutineScope {
            val pipeline = fakePipeline {
                decoding.complete(Unit)
                runBlocking { withTimeout(5000) { resume.await() } }
                first
            }
            launch { pipeline.assessFirst(frame(1)); called = true }
            withTimeout(5000) { decoding.await() }
            pipeline.cancel()
            resume.complete(Unit)
        }
        assertFalse(called)
        assertTrue(first.image.isRecycled)
    }

    private fun jpeg(ink: Int?, width: Int = 720, height: Int = 1280): ByteArray {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.DKGRAY)
        if (ink != null) {
            canvas.scale(width / 720f, height / 1280f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(224, 224, 224) }
            canvas.drawRect(110f, 64f, 610f, 1216f, paint)
            paint.color = ink
            paint.textSize = 32f
            for (y in 140..1180 step 48) {
                canvas.drawText("TEST ITEM $y", 140f, y.toFloat(), paint)
                canvas.drawText("7.50", 500f, y.toFloat(), paint)
            }
        }
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
        bitmap.recycle()
        return out.toByteArray()
    }

    @Test fun ordinaryLargeJpegIsDecodedOnceAndRetainedForOcr() = runBlocking {
        assertTrue(OpenCvRuntime.available)
        val width = 1080
        val height = 1920
        org.junit.Assume.assumeTrue(captureSide(width, height, Runtime.getRuntime().maxMemory()) > TEXT_SIZE)
        val printed = ByteBuffer.wrap(jpeg(Color.BLACK, width, height))
        val decoded = mutableListOf<ByteBuffer>()
        val pipeline = ShotPipeline(this, fullDecode = { jpeg ->
            decoded.add(jpeg)
            Scan.decode(ImageDecoder.createSource(jpeg), true, true, retainAnalysis = true)
        })
        assertNull(withTimeout(5000) { pipeline.assessFirst(printed) })
        val actual = pipeline.finish()
        try {
            assertSame(printed, decoded.single())
            assertEquals(Quality.CLEAR, actual.quality)
            assertNotNull(actual.analysis)
            val expected = Scan.decode(ImageDecoder.createSource(printed.duplicate()), true, true)
            try {
                assertTrue(expected.image.sameAs(actual.image))
            } finally {
                expected.release()
            }
        } finally {
            actual.release()
        }
    }

    @Test fun failedDecodeClosesTheAttemptWithoutASecondExposure() = runBlocking {
        val pipeline = fakePipeline { error("Damaged JPEG") }
        assertNull(withTimeout(5000) { pipeline.assessFirst(frame(1)) })
        assertTrue(runCatching { pipeline.finish() }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun realJpegsMatchTheSequentialDecoderPixelForPixel() = runBlocking {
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
        val pipeline = fakePipeline { bytes ->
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
            val pipeline = fakePipeline { bytes ->
                if (bytes.get().toInt() == bad) error("Damaged JPEG")
                good
            }
            pipeline.offer(frame(1))
            pipeline.offer(frame(2))
            assertSame(good, pipeline.finish())
            good.release()
        }
        val empty = fakePipeline { error("Unexpected frame") }
        assertTrue(runCatching { empty.finish() }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun timeoutReleasesTheFirstScanAndIgnoresLateCallbacks() = runBlocking {
        val first = scan(70.0)
        val started = CompletableDeferred<Unit>()
        var calls = 0
        coroutineScope {
            val pipeline = fakePipeline {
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
