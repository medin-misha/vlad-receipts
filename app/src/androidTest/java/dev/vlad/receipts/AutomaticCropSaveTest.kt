package dev.vlad.receipts

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AutomaticCropSaveTest {
    @Test fun savedJpegPixelsFollowTextInAllFourDirections() =
        checkOrientation(auto = true, directions = listOf(180, 180, 90, 270, 0))

    @Test fun manualReviewStartsUprightAndSavesTheUsersTurn() =
        checkOrientation(auto = false, directions = listOf(180))

    private fun checkOrientation(auto: Boolean, directions: List<Int>) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val batch = ReceiptSeries.start(auto, "Test orientation")
        val files = ReceiptStore(app.contentResolver)
        val model = withContext(Dispatchers.Main) { ReceiptsModel(app) }
        val page = createBitmap(800, 1200)
        Canvas(page).apply {
            drawColor(Color.DKGRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 226, 226)
                typeface = Typeface.MONOSPACE
                textSize = 26f
            }
            drawRect(150f, 100f, 650f, 1100f, paint)
            paint.color = Color.RED
            drawRect(180f, 130f, 250f, 190f, paint)
            paint.color = Color.DKGRAY
            drawText("TEST MARKET", 280f, 175f, paint)
            for (i in 0 until 18) drawText("SALE ITEM $i      1.99", 190f, 245f + i * 44, paint)
            drawText("TOTAL          35.82", 190f, 1050f, paint)
        }
        try {
            withContext(Dispatchers.Main) { model.resumeSeries(batch) }
            for ((index, angle) in directions.withIndex()) {
                val frame = Bitmap.createBitmap(page, 0, 0, page.width, page.height,
                    Matrix().apply { setRotate(angle.toFloat()) }, false)
                val bytes = ByteArrayOutputStream().use {
                    check(frame.compress(Bitmap.CompressFormat.JPEG, 95, it))
                    it.toByteArray()
                }
                val preview = PreviewSample(frame.luma(), frame.width)
                if (frame !== page) frame.recycle()
                withTimeout(30_000) {
                    withContext(Dispatchers.Main) {
                        model.receiptRemoved()
                        model.capture(listOf(ByteBuffer.wrap(bytes)), if (auto) preview else null)
                        while (model.busy != null) delay(10)
                        if (!auto) {
                            val review = (model.screen as Screen.Review).scan
                            val mark = review.image.getPixel(75, 75)
                            assertTrue(Color.red(mark) - Color.blue(mark) > 120)
                            model.rotate(review)
                            while (model.busy != null) delay(10)
                            model.save((model.screen as Screen.Review).scan)
                            while (model.busy != null) delay(10)
                        }
                        assertEquals("input=$angle ${model.message}", index + 1, model.sessionCount)
                    }
                }
                val receipt = SeriesStore(app, files).use { store ->
                    store.list(files.list()).single { it.id == batch.id }.items.last().receipt
                }
                // Read raw JPEG pixels, bypassing the viewer and EXIF orientation.
                val saved = app.contentResolver.openInputStream(receipt.uri)!!.use {
                    checkNotNull(BitmapFactory.decodeStream(it))
                }
                try {
                    assertTrue("input=$angle ${saved.width}x${saved.height}",
                        if (auto) saved.width in 500..560 && saved.height in 1000..1060
                        else saved.height in 500..560 && saved.width in 1000..1060)
                    val mark = saved.getPixel(if (auto) 75 else saved.width - 76, 75)
                    assertTrue("input=$angle auto=$auto misplaced corner", Color.red(mark) - Color.blue(mark) > 120)
                } finally {
                    saved.recycle()
                }
            }
        } finally {
            model.viewModelScope.cancel()
            page.recycle()
            SeriesStore(app, files).use { store ->
                store.list(files.list()).singleOrNull { it.id == batch.id }?.let { saved ->
                    saved.items.forEach { store.delete(saved, it) }
                }
            }
        }
    }

    @Test fun autoCapturePublishesCroppedJpegEvenWithDarkGrainOutsidePaper() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val batch = ReceiptSeries.start(true, "Test crop")
        val files = ReceiptStore(app.contentResolver)
        val model = withContext(Dispatchers.Main) { ReceiptsModel(app) }
        val image = createBitmap(800, 1200)
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            Canvas(image).apply {
                drawColor(Color.rgb(96, 96, 96))
                paint.color = Color.rgb(20, 20, 20)
                for (y in 0 until height step 41) drawRect(0f, y.toFloat(), 800f, y + 3f, paint)
                paint.color = Color.rgb(226, 226, 226)
                drawRect(196f, 115f, 604f, 1085f, paint)
                paint.color = Color.DKGRAY
                paint.typeface = Typeface.MONOSPACE
                paint.textSize = 24f
                for (i in 0 until 20) drawText("SALE ITEM $i      1.99", 226f, 190f + i * 41, paint)
                drawText("TOTAL            39.80", 226f, 1040f, paint)
            }
            val gray = image.luma()
            assertNull(receiptCrop(gray, image.width, image.height))
            val bytes = ByteArrayOutputStream().use {
                check(image.compress(Bitmap.CompressFormat.JPEG, 95, it))
                it.toByteArray()
            }
            withTimeout(30_000) {
                withContext(Dispatchers.Main) {
                    model.resumeSeries(batch)
                    model.capture(listOf(ByteBuffer.wrap(bytes)), PreviewSample(gray, image.width))
                    while (model.busy != null) delay(10)
                    assertEquals(model.message, 1, model.sessionCount)
                }
            }
            SeriesStore(app, files).use { store ->
                val item = store.list(files.list()).single { it.id == batch.id }.items.single()
                val saved = files.preview(item.receipt)
                try {
                    assertTrue(saved.width in 410..550 && saved.height in 972..1140)
                    assertTrue(Color.red(saved.getPixel(1, 1)) < 150)
                    assertTrue(Color.red(saved.getPixel(saved.width / 2, saved.height - 2)) < 150)
                } finally {
                    saved.recycle()
                }
            }
        } finally {
            model.viewModelScope.cancel()
            image.recycle()
            SeriesStore(app, files).use { store ->
                store.list(files.list()).singleOrNull { it.id == batch.id }?.let { saved ->
                    saved.items.forEach { store.delete(saved, it) }
                }
            }
        }
    }
}
