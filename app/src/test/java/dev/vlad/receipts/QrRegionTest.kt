package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class QrRegionTest {
    private val w = 720
    private val h = 900
    private val paper = Paper(60, 90, 660, 810)

    // Version 1 QR for the fictional "DEMO SHOP 12.34", 20 pixels per module.
    private val symbol = """
        111111101001101111111
        100000100010101000001
        101110100000101011101
        101110100011101011101
        101110100100001011101
        100000100111101000001
        111111101010101111111
        000000001001000000000
        110110100010101000001
        011011001001010011101
        100000101111110000111
        010010010101010010100
        100000101010001101101
        000000001000011001011
        111111100100110011100
        100000100100001101110
        101110101101100101110
        101110101100000110000
        101110100101111010011
        100000101101111000111
        111111101000101110000
    """.trimIndent().lines()

    private fun ticket(text: Boolean = true) = IntArray(w * h) {
        val x = it % w
        val y = it / w
        when {
            x !in paper.left until paper.right || y !in paper.top until paper.bottom -> 55
            text && y in 150..274 && y % 32 < 14 && x in 130..590 && x % 13 < 4 -> 42
            x in 150..569 && y in 310..729 && symbol[(y - 310) / 20][(x - 150) / 20] == '1' -> 36
            else -> 224
        }
    }

    private fun blur(rows: IntRange): IntArray {
        val src = ticket()
        val out = src.copyOf()
        for (y in rows) for (x in 110..610) {
            var sum = 0
            for (dy in -4..4) for (dx in -4..4) sum += src[(y + dy) * w + x + dx]
            out[y * w + x] = sum / 81
        }
        return out
    }

    @Test fun softCodeCannotVetoSharpTextOrPullFocusAwayFromIt() {
        var gray = blur(300..740)
        // The unmasked centre alone would have triggered automatic refocus.
        assertEquals(Quality.BLURRY, Sharpness.check(gray, w, h, paper, qr = null))
        for (turn in 0..3) {
            val width = if (turn % 2 == 0) w else h
            val height = gray.size / width
            val box = if (width == w) paper else Paper(90, 60, 810, 660)
            val qr = requireNotNull(QrRegion.find(gray, width, box))
            assertTrue(qr.contains(width / 2, height / 2))
            assertEquals(Quality.CLEAR, Sharpness.check(gray, width, height, box))
            val target = FocusTarget.locate(gray, width, height, box).rotated((360 - turn * 90) % 360)
            assertTrue("turn=$turn target=$target", target.y * h in 150f..275f)
            gray = IntArray(gray.size) { gray[(height - 1 - it % height) * width + it / height] }
        }
    }

    @Test fun sharpCodeCannotHideBlurredOrMissingText() {
        assertEquals(Quality.BLURRY, Sharpness.check(blur(140..284), w, h, paper))
        assertEquals(Quality.NO_DETAIL, Sharpness.check(ticket(text = false), w, h, paper))
    }

    @Test fun softCodeAtTheEndOfARollDoesNotCountAsSeveralBlurryLines() {
        val roll = Paper(70, 60, 330, 1140)
        val width = 400
        val height = 1200
        val src = IntArray(width * height) {
            val x = it % width
            val y = it / width
            when {
                x !in 70..329 || y !in 60..1139 -> 60
                y in 80..902 && x in 96..300 && x % 9 < 3 && y % 19 < 8 -> 42
                x in 116..283 && y in 935..1102 && symbol[(y - 935) / 8][(x - 116) / 8] == '1' -> 36
                else -> 228
            }
        }
        val gray = src.copyOf()
        for (y in 930..1107) for (x in 110..290) {
            var sum = 0
            for (dy in -3..3) for (dx in -3..3) sum += src[(y + dy) * width + x + dx]
            gray[y * width + x] = sum / 49
        }
        assertEquals(RollDetail.SOFT_END, rollDetail(gray, width, height, roll, qr = null))
        assertEquals(RollDetail.INCONCLUSIVE, rollDetail(gray, width, height, roll))
        val sweep = requireNotNull(FocusSweep.plan(gray, width, height, roll))
        assertTrue(sweep.targets.last().y * height < 905)
    }

    @Test fun tiltedTicketKeepsItsOwnContourAndCodeInsideTheCrop() {
        val src = ticket()
        val gray = IntArray(h * h) {
            val x = it % h - h / 2
            val y = it / h - h / 2
            val u = (x * .966 + y * .259).toInt() + w / 2
            val v = (y * .966 - x * .259).toInt() + h / 2
            if (u in 0 until w && v in 0 until h) src[v * w + u] else 55
        }
        val area = requireNotNull(ReceiptDetector().observe(gray, h, h).qualityArea(h, h))
        assertTrue(area.width in 760..770 && area.height in 845..855)
        val qr = requireNotNull(QrRegion.find(gray, h, area))
        assertTrue(qr.contains(450, 450))
        assertFalse(qr.contains(520, 200))
        val scaled = qr.scaled(1.4f, 1.41f)
        assertTrue(scaled.contains(630, 635))
        assertFalse(scaled.contains(728, 282))
        val crop = requireNotNull(receiptCrop(gray, h, h))
        assertTrue(crop.sourceBounds.width >= area.width && crop.sourceBounds.height >= area.height)
    }

    @Test fun twoFindersAndTextAreNotEnoughToMaskAnything() {
        val gray = ticket()
        for (y in 310..449) gray.fill(224, y * w + 430, y * w + 570)
        assertNull(QrRegion.find(gray, w, paper))
        assertEquals(FocusTarget(.5f, .5f), FocusTarget.locate(gray, w, h, paper))
    }
}
