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
                Color.rgb(it % w % 256, it / w % 256, (it * 17) % 256)
            }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            assertTrue(bitmap.hasAlpha())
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
                    if (decoded != pixels[i]) fail("Decoded pixel $i differs from the original")
                }
            }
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
