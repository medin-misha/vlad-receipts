package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSizeTest {
    private val mib = 1024L * 1024

    @Test fun keepsNativeDetailUpToTheLongEdgeLimit() {
        assertEquals(1920, captureSide(1080, 1920, 128 * mib))
        assertEquals(4032, captureSide(4032, 3024, 512 * mib))
        assertEquals(4096, captureSide(6000, 8000, 512 * mib))
    }

    @Test fun adjustsToHeapAndFrameAreaRegardlessOfOrientation() {
        val small = captureSide(4000, 3000, 128 * mib)
        val medium = captureSide(4000, 3000, 256 * mib)
        assertTrue(small in 1 until 2560)
        assertTrue(medium in 2561 until 4000)
        assertEquals(medium, captureSide(3000, 4000, 256 * mib))
        assertTrue(captureSide(4000, 4000, 256 * mib) < medium)
        assertTrue(captureSide(4000, 2250, 256 * mib) > medium)
    }

    @Test fun accountsForAllFiveBuffersEvenAtARoundingBoundary() {
        val heap = 2L * 5 * 4 * 3000 * 2000
        assertEquals(3000, captureSide(6000, 4000, heap))
        assertEquals(2999, captureSide(6000, 4000, heap - 1))
    }
}
