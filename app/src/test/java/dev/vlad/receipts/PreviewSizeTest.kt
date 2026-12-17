package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewSizeTest {
    private val mib = 1024L * 1024

    @Test fun rendersOrdinaryPagesAtUpTo4096Pixels() {
        assertEquals(3072 to 4096, previewSize(675, 900, 512 * mib))
        assertEquals(4096 to 3072, previewSize(900, 675, 512 * mib))
        assertEquals(4096 to 4096, previewSize(900, 900, 512 * mib))
    }

    @Test fun keepsDetailAcrossNarrowPaperInEitherOrientation() {
        assertEquals(2048 to 6144, previewSize(300, 900, 512 * mib))
        assertEquals(2000 to 8000, previewSize(225, 900, 512 * mib))
        assertEquals(8000 to 1000, previewSize(800, 100, 256 * mib))
    }

    @Test fun threeArgbPreviewsFitWithinHalfTheHeapAfterRounding() {
        val heap = 128 * mib
        val (width, height) = previewSize(438, 900, heap)
        assertTrue(height in 2401 until 4096)
        assertTrue(width.toLong() * height * 4 * 3 <= heap / 2)
        assertEquals(height * 438.0 / 900, width.toDouble(), 0.5)

        val exact = 2L * 3 * 4 * 3000 * 2000
        assertEquals(2000 to 3000, previewSize(600, 900, exact))
        assertEquals(1999 to 2999, previewSize(600, 900, exact - 1))
    }
}
