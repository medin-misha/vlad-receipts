package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class PdfPaperTest {
    private fun rgb(value: Int) = -0x1000000 or (value * 0x010101)

    @Test fun keepsPaperAndBoostsInkAgainstPaperByTwentyPercent() {
        val gray = IntArray(320 * 480) { 220 }
        val page = PdfPaper(gray, 320, 480, 320, 480)
        assertEquals(Paper(0, 0, 320, 480), page.bounds)
        val pixels = IntArray(320) { rgb(220) }
        pixels[1] = rgb(120)
        pixels[2] = rgb(70)
        pixels[3] = rgb(20)
        pixels[4] = rgb(0)
        pixels[5] = 0xff2866ff.toInt()
        page.enhance(pixels, pixels.size)
        assertArrayEquals(intArrayOf(rgb(220), rgb(100), rgb(40), rgb(0), rgb(0), 0xff2866ff.toInt()),
            pixels.copyOf(6))
    }

    @Test fun preservesLimitedMarginsInBothOrientations() {
        for (vertical in listOf(true, false)) for (pad in listOf(0, 1, 3)) {
            val w = if (vertical) 160 else 500
            val h = if (vertical) 500 else 160
            val box = if (vertical) Paper(15, pad, w - 15, h - pad) else Paper(pad, 15, w - pad, h - 15)
            val photo = IntArray(w * h) {
                if (it % w in box.left until box.right && it / w in box.top until box.bottom) 225 else 60
            }
            assertEquals(Paper(0, 0, w, h), PdfPaper(photo, w, h, w, h).bounds)
        }
    }

    @Test fun marginIsMeasuredAtFullResolutionAndKeepsBothEndsOfAStitchedRoll() {
        val sample = IntArray(140 * 450) { if (it % 140 in 10..129) 220 else 50 }
        val page = PdfPaper(sample, 140, 450, 420, 1350)
        assertEquals(Paper(14, 0, 406, 1350), page.bounds)
        assertNull(page.warp)
    }

    @Test fun savingAnAlreadyCroppedPhotoKeepsTheSameBorder() {
        val w = 360
        val h = 640
        val gray = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                x !in 50 + (y / 17) % 11..299 || y !in 80..559 -> 50
                y in 120..520 && y % 32 < 10 && x in 80..275 && x % 8 < 3 -> 120
                else -> 220
            }
        }
        val page = PdfPaper(gray, w, h, w, h)
        assertNull(page.warp)
        assertEquals(Paper(35, 65, 315, 575), page.bounds)
        val scan = requireNotNull(ReceiptRectifier.correct(IntArray(gray.size) { rgb(gray[it]) }, w, h))
        assertTableMargin(scan, 50)
        val cropped = IntArray(scan.pixels.size) { scan.pixels[it] and 255 }
        val saved = PdfPaper(cropped, scan.width, scan.height, scan.width, scan.height)
        assertNull(saved.warp)
        assertEquals(Paper(0, 0, 280, 510), saved.bounds)
    }

    @Test fun tiltedPaperKeepsTableOutsideAllFourEdges() {
        val w = 480
        val h = 640
        val gray = IntArray(w * h) {
            val x = it % w - 80 - (it / w - 60) / 8
            val y = it / w - 60
            when {
                x !in 0..279 || y !in 0..519 -> 50
                y in 20..495 && y % 24 < 8 && x in 10..270 && x % 7 < 2 -> 120
                else -> 220
            }
        }
        val page = PdfPaper(gray, w, h, w, h)
        val projected = requireNotNull(ReceiptRectifier.rectify(IntArray(gray.size) { rgb(gray[it]) },
            w, h, requireNotNull(page.warp)))
        assertTrue(projected.width in 310..315 && projected.height in 550..560)
        assertTableMargin(projected, 50)
        assertTrue(projected.pixels.any { (it and 255) == 120 })
    }

    @Test fun withoutAContourPreserveTheEntireFrameIncludingEdgePrint() {
        val gray = IntArray(300 * 480) { if (it % 300 < 10 && it / 300 % 20 < 8) 120 else 220 }
        val page = PdfPaper(gray, 300, 480, 900, 1440)
        assertEquals(Paper(0, 0, 900, 1440), page.bounds)
        val stripe = IntArray(900) { rgb(120) }
        page.enhance(stripe, stripe.size)
        assertTrue(stripe.all { it == rgb(100) })
    }

    @Test fun removesTorchHaloAroundSmallTicketAtCaptureResolution() {
        val photo = IntArray(360 * 480) {
            val x = it % 360
            val y = it / 360
            when {
                x !in 45..315 || y !in 75..405 -> 55
                x !in 110..209 || y !in 180..257 -> 205
                y in 195..244 && y % 10 < 4 && x in 120..199 && x % 6 < 2 -> 42
                else -> 222
            }
        }
        val page = PdfPaper(photo, 360, 480, 1080, 1440)
        assertEquals(Paper(314, 524, 646, 790), page.bounds)
    }

    @Test fun curvedEdgesKeepTableAndSolidPrintedRulesSurvive() {
        val w = 360
        val h = 480
        fun edge(y: Int) = 60 + (15 * kotlin.math.sin(y * .08)).toInt()
        val gray = IntArray(w * h) {
            val x = it % w
            val y = it / w
            when {
                y !in 30..449 || x !in edge(y) until 300 -> 65
                y in 151..152 || y % 24 < 8 && x in 90..270 && x % 7 < 2 -> 120
                else -> 220
            }
        }
        val page = PdfPaper(gray, w, h, w, h)
        val box = page.bounds
        assertEquals(Paper(31, 15, 315, 465), box)
        val stripe = IntArray(box.width)
        for (y in box.top until box.bottom) {
            for (i in stripe.indices) stripe[i] = rgb(gray[y * w + box.left + i])
            page.enhance(stripe, stripe.size)
            for (i in stripe.indices) {
                val original = gray[y * w + box.left + i]
                val expected = when (original) {
                    65 -> rgb(34)
                    120 -> rgb(100)
                    else -> rgb(220)
                }
                if (stripe[i] != expected) fail("Unexpected pixel at ${i + box.left}, $y")
            }
        }
    }
}
