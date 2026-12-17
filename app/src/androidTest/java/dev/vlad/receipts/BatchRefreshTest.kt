package dev.vlad.receipts

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class BatchRefreshTest {
    @Test fun resumeAndSavesDeferTheArchiveUntilExitAndRetakeKeepsOrder() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val batch = ReceiptSeries.start(false, "Test batch")
        val files = ReceiptStore(app.contentResolver)
        val model = withContext(Dispatchers.Main) { ReceiptsModel(app) }
        try {
            withTimeout(15_000) {
                withContext(Dispatchers.Main) {
                    suspend fun saveReviewed(number: Int) {
                        val image = createBitmap(240, 480).apply { eraseColor(Color.WHITE) }
                        Canvas(image).drawText("Test item $number", 30f, 60f, Paint().apply { textSize = 24f })
                        val scan = Scan(image, Quality.CLEAR, true)
                        model.expand(scan)
                        model.back()
                        assertTrue(model.screen is Screen.Review)
                        model.save(scan)
                        while (model.busy != null) delay(10)
                        image.recycle()
                    }

                    model.refresh() // An in-flight refresh must not overwrite the camera snapshot.
                    model.resumeSeries(batch)
                    for (n in 1..2) {
                        saveReviewed(n)
                        assertEquals(Screen.Camera, model.screen)
                        assertEquals(n, model.sessionCount)
                    }
                    model.refresh() // Android resumes the activity inside the session.
                    model.viewModelScope.coroutineContext.job.children.toList().joinAll()
                    assertNull(model.receipts)
                    assertTrue(model.series.isEmpty())
                    assertEquals(2, model.sessionCount)

                    model.back()
                    assertEquals(Screen.SeriesDetail(batch.id), model.screen)
                    while (model.receipts == null) delay(10)
                    val saved = model.series.single { it.id == batch.id }
                    assertEquals(2, saved.items.size)
                    model.resumeSeries(saved, saved.items.first())
                    saveReviewed(3)
                    assertEquals(Screen.SeriesDetail(batch.id), model.screen)
                    val updated = model.series.single { it.id == batch.id }
                    assertEquals(saved.items.map { it.id }, updated.items.map { it.id })
                    assertNotEquals(saved.items.first().receipt.uri, updated.items.first().receipt.uri)
                    assertEquals(saved.items.last(), updated.items.last())
                }
            }
        } finally {
            model.viewModelScope.cancel()
            SeriesStore(app, files).use { store ->
                store.list(files.list()).singleOrNull { it.id == batch.id }?.let { saved ->
                    saved.items.forEach { store.delete(saved, it) }
                }
            }
        }
    }
}
