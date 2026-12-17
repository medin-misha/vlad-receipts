package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import org.junit.Assert.*
import org.junit.Test

class HeldReceiptTest {
    private val w = 360
    private val h = 480
    private val sheet = Paper(90, 50, 270, 430)

    // Rounded fingertips cover the margin. The rest of each hand can be as
    // bright as the paper and can run all the way to the edge of the photo.
    private fun photo(inset: Int = 0, tilt: Int = 0, light: Int = 220, top: Int = sheet.top) =
        IntArray(w * h) {
            val x = it % w
            val y = it / w
            val u = x - (y - h / 2) * tilt / 100
            val dx = maxOf(0, minOf(x, w - 1 - x) - 74)
            val dy = y - if (x < w / 2) 153 else 312
            when {
                x in inset until w - inset && dx * dx + dy * dy < 32 * 32 -> light
                u !in sheet.left until sheet.right || y !in top until sheet.bottom -> 50
                u in 118..245 && u % 8 < 3 && y in 67..414 && y % 22 < 8 -> 35
                else -> 225
            }
        }

    @Test fun bothHandsCanTouchTheFrameInEitherOrientation() {
        val detector = ReceiptDetector()
        for (light in listOf(225, 220, 180)) {
            val gray = photo(light = light)
            val rotated = IntArray(gray.size) { gray[(h - 1 - it % h) * w + it / h] }
            for ((frame, width) in listOf(gray to w, rotated to h)) {
                val height = frame.size / width
                val expected = if (width == w) sheet else Paper(50, 90, 430, 270)
                val seen = detector.observe(frame, width, height)
                assertEquals("light=$light, width=$width", expected, seen.box)
                assertTrue(seen.printed)
                assertFalse(seen.clipped)
            }
        }
    }

    @Test fun handsInsidePhotoDoNotEnlargeThePdfOrRemoveInk() {
        val gray = photo(inset = 29, light = 182)
        val crop = Paper(75, 35, 285, 445)
        assertEquals(crop, PdfPaper(gray, w, h, w, h).bounds)
        val pixels = IntArray(gray.size) { -0x1000000 or (gray[it] * 0x010101) }
        val scan = requireNotNull(ReceiptRectifier.correct(pixels, w, h))
        assertArrayEquals(crop.corners(), scan.corners, 0f)
        assertEquals(gray.count { it == 35 }, scan.pixels.count { it and 255 == 35 })
    }

    @Test fun shortEdgesSurviveAShadowAndACoveredCorner() {
        val gray = photo(inset = w)
        val noise = java.util.Random(27)
        for (i in gray.indices) {
            val x = i % w
            val y = i / w
            val dx = x - if (y < h / 2) 108 else 184
            val dy = maxOf(0, minOf(y, h - 1 - y) - 39)
            val radiusSquared = dx * dx + dy * dy
            val value = when {
                radiusSquared < 25 * 25 -> 212
                radiusSquared < 28 * 28 && gray[i] == 225 -> 108
                else -> gray[i]
            }
            gray[i] = value + noise.nextInt(13) - 6
        }
        // Keep the small six-pixel bulge on the left as we would a curled edge.
        assertEquals(sheet.copy(left = 84), ReceiptDetector().find(gray, w, h))
        assertEquals(Paper(69, 35, 285, 445), PdfPaper(gray, w, h, w, h).bounds)
    }

    @Test fun visiblePartsOfSlopingEdgesStillGuidePerspective() {
        val gray = photo(tilt = 7)
        val page = PdfPaper(gray, w, h, w, h)
        val warp = requireNotNull(page.warp)
        assertTrue("width=${warp.width}", warp.width in 210..245)
        assertTrue("height=${warp.height}", warp.height in 410..420)
    }

    @Test fun realCutAndExtraPricesOutsideTheProposedBoxVetoRecovery() {
        val prices = photo()
        for (y in 291..333) for (x in 293..342) {
            if (y % 14 < 6 && x % 7 < 3) prices[y * w + x] = 38
        }
        for (gray in listOf(photo(top = 0), prices)) {
            assertNull(ReceiptDetector().find(gray, w, h))
            val bounds = PdfPaper(gray, w, h, w, h).bounds
            assertEquals(0, bounds.left)
            assertEquals(w, bounds.right)
        }
    }
}
