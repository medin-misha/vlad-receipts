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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ShotPipelineTest {
    private fun scan(score: Double) = Scan(createBitmap(16, 16), Quality.CLEAR, true, score)
    private fun frame(id: Int) = ByteBuffer.wrap(byteArrayOf(id.toByte()))

    private fun CoroutineScope.fakePipeline(decode: (ByteBuffer) -> Scan) =
        ShotPipeline(this) { ShotCandidate(decode(it)) }

    @Test fun clearTextNeedsOnlyOneJpeg() = runBlocking {
        val first = scan(70.0)
        val pipeline = fakePipeline { first }
        val retry = CompletableDeferred<Boolean>()
        pipeline.assessFirst(frame(1)) { retry.complete(it.retry) }
        assertFalse(withTimeout(5000) { retry.await() })
        assertSame(first, pipeline.finish())
        first.release()
    }

    @Test fun unreliableFirstExposureRequestsAnotherAndKeepsTheBetterOne() = runBlocking {
        for (first in listOf(scan(0.0), scan(80.0).copy(quality = Quality.BLURRY), null)) {
            val second = scan(65.0)
            val pipeline = fakePipeline { bytes ->
                if (bytes.get().toInt() == 1) first ?: error("Bad JPEG") else second
            }
            val retry = CompletableDeferred<Boolean>()
            pipeline.assessFirst(frame(1)) { retry.complete(it.retry) }
            assertTrue(withTimeout(5000) { retry.await() })
            pipeline.offer(frame(2))
            assertSame(second, pipeline.finish())
            if (first != null) assertTrue(first.image.isRecycled)
            second.release()
        }
    }

    @Test fun weakBandsRequestTwoTargetsAndFailedDonorKeepsBestOriginal() = runBlocking {
        val targets = listOf(FocusTarget(.3f, .8f), FocusTarget(.4f, .2f))
        val scans = listOf(scan(50.0), scan(65.0), scan(55.0))
        scans.first().refocus = targets
        val pipeline = ShotPipeline(this, fullDecode = { throw IllegalStateException("Bad donor") }) {
            ShotCandidate(scans[it.get(0).toInt()], source = it)
        }
        val plan = CompletableDeferred<ExposurePlan>()
        pipeline.assessFirst(frame(0)) { plan.complete(it) }
        assertEquals(ExposurePlan(true, targets), withTimeout(5000) { plan.await() })
        pipeline.offer(frame(1))
        pipeline.offer(frame(2))
        val best = pipeline.finish()
        assertSame(scans[1], best)
        assertFalse(best.image.isRecycled)
        assertTrue(scans[0].image.isRecycled && scans[2].image.isRecycled)
        best.release()
    }

    private fun plannedPair() = checkNotNull(FocusSweep.plan(IntArray(360 * 720), 360, 720,
        ReceiptDetector.Paper(80, 60, 280, 660)))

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
        }) { error("Unexpected preview decode") }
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
            }) { error("Unexpected preview decode") }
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
            pipeline.assessFirst(frame(1)) { called = true }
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

    @Test fun onlyTheWinningLargeJpegIsFullyDecodedAndRetainedForOcr() = runBlocking {
        assertTrue(OpenCvRuntime.available)
        val width = 1080
        val height = 1920
        org.junit.Assume.assumeTrue(captureSide(width, height, Runtime.getRuntime().maxMemory()) > TEXT_SIZE)
        val blank = ByteBuffer.wrap(jpeg(null, width, height))
        val printed = ByteBuffer.wrap(jpeg(Color.BLACK, width, height))
        val decoded = mutableListOf<ByteBuffer>()
        val pipeline = ShotPipeline(this, fullDecode = { jpeg ->
            decoded.add(jpeg)
            Scan.decode(ImageDecoder.createSource(jpeg), true, true, retainAnalysis = true)
        })
        val retry = CompletableDeferred<Boolean>()
        pipeline.assessFirst(blank) { retry.complete(it.retry) }
        assertTrue(withTimeout(5000) { retry.await() })
        pipeline.offer(printed)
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

    @Test fun failedFullDecodeNeverPublishesTheReducedCopy() = runBlocking {
        val reduced = scan(75.0)
        val pipeline = ShotPipeline(this, fullDecode = { error("Full decode failed") }) {
            ShotCandidate(reduced, it)
        }
        pipeline.offer(frame(1))
        val failure = runCatching { pipeline.finish() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(reduced.image.isRecycled)
    }

    @Test fun realJpegsMatchTheSequentialDecoderPixelForPixel() = runBlocking {
        val pair = listOf(jpeg(Color.GRAY), jpeg(Color.BLACK))
        val reference = bestShot(pair) { Scan.decode(ImageDecoder.createSource(ByteBuffer.wrap(it)), true, true) }
        val pipeline = ShotPipeline(this, fullDecode = { error("Unnecessary second decode") })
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
