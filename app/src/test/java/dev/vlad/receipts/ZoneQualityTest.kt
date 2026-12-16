package dev.vlad.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneQualityTest {
    private val sharp = DirectionalEdges(96.0, 88.0, 1250.0) to 400.0
    private val soft = DirectionalEdges(32.0, 30.0, 240.0) to 20.0
    private val motionX = DirectionalEdges(29.0, 97.0, 900.0) to 320.0
    private val motionY = DirectionalEdges(97.0, 29.0, 900.0) to 320.0

    private fun quality(vararg samples: Pair<DirectionalEdges, Double>): ZoneQuality {
        val zones = TextZones()
        for ((edges, laplacian) in samples) zones.add(edges, laplacian)
        return zones.quality()
    }

    @Test fun emptyMarginsAndBarcodesDoNotVote() {
        val blank = DirectionalEdges(5.0, 4.0, 6.0) to 25.0
        val bars = DirectionalEdges(170.0, 14.0, 1200.0) to 460.0
        val tiltedBars = DirectionalEdges(42.0, 125.0, 7500.0) to 1800.0
        assertEquals(ZoneQuality(false, 0.0), quality(blank, bars, tiltedBars))
        assertEquals(quality(sharp), quality(sharp, blank, bars, tiltedBars))
        assertTrue(quality(soft, soft, bars, blank, tiltedBars).blurry)
    }

    @Test fun motionRequiresRepeatedEvidenceAlongTheSameAxis() {
        assertFalse(quality(motionX, motionX, motionY, motionY).blurry)
        assertFalse(quality(motionX, motionX, motionX, sharp, sharp, sharp, sharp).blurry)
        for (motion in listOf(motionX, motionY)) {
            assertTrue(quality(motion, motion, motion, sharp, sharp, sharp).blurry)
        }
    }

    @Test fun severalSoftZonesMatterEvenWithSharpTextElsewhere() {
        assertFalse(quality(soft, sharp, sharp, sharp).blurry)
        assertTrue(quality(soft, soft, sharp, sharp, sharp, sharp, sharp, sharp).blurry)
        assertFalse(quality(soft, soft, sharp, sharp, sharp, sharp, sharp, sharp, sharp).blurry)
        val faint = soft.first to 110.0
        assertFalse(quality(faint, faint, sharp, sharp).blurry)
    }

    @Test fun rankRewardsBothAxesAndLocalDetailWithoutFavoringDensePrint() {
        val clear = quality(sharp).score
        assertTrue(clear in 0.0..100.0)
        assertTrue(clear > quality(motionX).score)
        assertEquals(quality(motionX).score, quality(motionY).score, 1e-8)
        assertTrue(clear > quality(sharp, sharp, soft).score)
        assertTrue(clear > zoneScore(sharp.first, 80.0))
        assertEquals(clear, zoneScore(sharp.first.copy(energy = 625.0), 200.0), 1e-8)
    }
}
