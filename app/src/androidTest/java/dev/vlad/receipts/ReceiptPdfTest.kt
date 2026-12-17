package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Test

class ReceiptPdfTest {
    private fun compareWithAndroid(bitmap: Bitmap, inspect: (File) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("receipt", ".pdf", cache)
        fun render(automatic: Boolean): Bitmap {
            writeReceiptPdf(bitmap, automatic) { file.outputStream() }
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(descriptor).use { renderer ->
                assertEquals(1, renderer.pageCount)
                renderer.openPage(0).use { page ->
                    val view = createBitmap(page.width, page.height)
                    page.render(view, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return view
                }
            }
        }
        try {
            val standard = render(false)
            val fast = render(true)
            inspect(file)
            assertTrue("Android rendering differs for ${bitmap.width} × ${bitmap.height}", standard.sameAs(fast))
            standard.recycle()
            fast.recycle()
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    @Test fun opaqueRgbIsLosslessAcrossStripesAndBothOrientations() {
        for ((w, h) in listOf(317 to 677, 677 to 317)) {
            val bitmap = createBitmap(w, h)
            val pixels = IntArray(w * h) {
                if (it % w in 5 until w - 5 && it / w in 5 until h - 5)
                    Color.rgb(it % w % 256, it / w % 256, (it * 17) % 256)
                else Color.WHITE
            }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            assertTrue(bitmap.hasAlpha())
            PdfPaper(bitmap.luma(), w, h, w, h).enhance(pixels, pixels.size)
            compareWithAndroid(bitmap) { file ->
                val bytes = file.readBytes()
                val contents = String(bytes, Charsets.ISO_8859_1)
                val marker = "/Length 6 0 R >>\nstream\n"
                val index = contents.indexOf(marker)
                assertTrue("Expected a streamed RGB image", index >= 0)
                val start = index + marker.length
                val rgb = InflaterInputStream(bytes.inputStream(start, bytes.size - start)).use { it.readBytes() }
                assertEquals(3 * pixels.size, rgb.size)
                for (i in pixels.indices) {
                    val decoded = Color.rgb(rgb[3 * i].toInt() and 255,
                        rgb[3 * i + 1].toInt() and 255, rgb[3 * i + 2].toInt() and 255)
                    if (decoded != pixels[i]) fail("Decoded pixel $i differs from the prepared raster")
                }
            }
        }
    }

    @Test fun bothEncodersKeepTableMarginAndIncreaseInkContrastWithoutChangingSource() {
        val bitmap = createBitmap(360, 640)
        val pixels = IntArray(360 * 640) {
            val x = it % 360
            val y = it / 360
            // The widest row is 250 px across. Add 15 px on each side.
            val left = 50 + (y / 17) % 11
            val value = when {
                x !in left..299 || y !in 80..559 -> 50
                y in 120..520 && y % 32 < 10 && x in 80..275 && x % 8 < 3 -> 120
                else -> 220
            }
            Color.rgb(value, value, value)
        }
        bitmap.setPixels(pixels, 0, 360, 0, 0, 360, 640)
        compareWithAndroid(bitmap) { file ->
            val bytes = file.readBytes()
            val contents = String(bytes, Charsets.ISO_8859_1)
            assertTrue(contents.contains("/MediaBox [0 0 494 900]"))
            assertTrue(contents.contains("/Width 280 /Height 510"))
            assertFalse(contents.contains("1 1 1 rg"))
            val marker = "/Length 6 0 R >>\nstream\n"
            val start = contents.indexOf(marker) + marker.length
            val rgb = InflaterInputStream(bytes.inputStream(start, bytes.size - start)).use { it.readBytes() }
            assertEquals(280 * 510 * 3, rgb.size)
            for (i in 0 until 280 * 510) {
                val source = pixels[(65 + i / 280) * 360 + 35 + i % 280]
                val expected = when (Color.red(source)) {
                    50 -> 16
                    120 -> 100
                    else -> 220
                }
                for (c in 0..2) assertEquals(expected, rgb[i * 3 + c].toInt() and 255)
            }
            val unchanged = IntArray(pixels.size)
            bitmap.getPixels(unchanged, 0, 360, 0, 0, 360, 640)
            assertArrayEquals(pixels, unchanged)
        }
    }

    @Test fun transparencyInLastStripeRewritesWholePageWithAndroid() {
        val image = createBitmap(301, 799)
        image.eraseColor(Color.BLUE)
        image.setPixel(300, 798, Color.TRANSPARENT)
        compareWithAndroid(image) { file ->
            assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("/Length 6 0 R >>"))
        }
    }

    @Test fun failedFirstOutputIsRetriedOnceAndSecondFailurePropagates() {
        val bitmap = createBitmap(120, 170)
        bitmap.eraseColor(Color.WHITE)
        var opens = 0
        try {
            writeReceiptPdf(bitmap, true) {
                opens++
                if (opens == 2) throw IOException("Storage unavailable")
                object : OutputStream() {
                    override fun write(value: Int) {
                        throw IOException("Failed first stream")
                    }
                }
            }
            fail("A failed fallback must not be published")
        } catch (_: IOException) {
            assertEquals(2, opens)
        } finally {
            bitmap.recycle()
        }
    }
}
