package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat

class SharpnessBuffersTest {
    @Test fun changingTileSizesAndContentMatchFreshBuffersExactly() {
        assertTrue(OpenCvRuntime.available)
        val source = Mat(191, 257, CvType.CV_8UC1)
        try {
            source.put(0, 0, ByteArray(191 * 257) { i ->
                (if (i % 257 % 7 < 4 && i / 257 % 19 < 8) 22 else 220).toByte()
            })
            SharpnessBuffers().use { buffers ->
                for (width in listOf(180, 181, 27, 180, 32)) {
                    val tile = source.submat(5, 5 + width / 2, 9, 9 + width)
                    try {
                        assertEquals(directionalEdges(tile), buffers.directionalEdges(tile))
                        assertEquals(laplacianVariance(tile), buffers.laplacianVariance(tile), 0.0)
                    } finally {
                        tile.release()
                    }
                }
            }
        } finally {
            source.release()
        }
    }

    @Test fun sameShapeReusesMemoryAndExitReleasesIt() {
        assertTrue(OpenCvRuntime.available)
        val tile = Mat(64, 128, CvType.CV_8UC1)
        try {
            val buffers = SharpnessBuffers()
            buffers.use {
                tile.put(0, 0, ByteArray(64 * 128) { (it * 199).toByte() })
                it.directionalEdges(tile)
                it.laplacianVariance(tile)
                val values = it.values
                val gradient = it.gradient.dataAddr()
                val laplacian = it.laplacian.dataAddr()
                tile.put(0, 0, ByteArray(64 * 128) { 210.toByte() })
                assertEquals(DirectionalEdges(0.0, 0.0, 0.0), it.directionalEdges(tile))
                assertEquals(0.0, it.laplacianVariance(tile), 0.0)
                assertSame(values, it.values)
                assertEquals(gradient, it.gradient.dataAddr())
                assertEquals(laplacian, it.laplacian.dataAddr())
            }
            assertTrue(buffers.gradient.empty())
            assertTrue(buffers.laplacian.empty())
            assertTrue(buffers.mean.empty())
            assertTrue(buffers.stdDev.empty())
        } finally {
            tile.release()
        }
    }
}
