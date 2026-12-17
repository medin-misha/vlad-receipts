package dev.vlad.receipts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiptCornersTest {
    private val w = 360
    private val h = 480
    private val straight = floatArrayOf(70f, 35f, 290f, 35f, 290f, 445f, 70f, 445f)
    private val trapezoid = floatArrayOf(95f, 52f, 268f, 30f, 310f, 437f, 50f, 418f)

    // Rasterize pixel centers inside a known clockwise contour with paper margins and ink.
    private fun render(points: FloatArray) = IntArray(w * h) {
        val x = it % w
        val y = it / w
        val inside = (0..6 step 2).all { a ->
            val b = (a + 2) % 8
            (points[b] - points[a]) * (y + .5f - points[a + 1]) >=
                (points[b + 1] - points[a + 1]) * (x + .5f - points[a])
        }
        when {
            !inside -> 65 + x / 10
            x in 110..248 && x % 9 < 4 && y in 75..392 && y % 25 < 9 -> 35
            else -> 232 - y / 16
        }
    }

    private fun find(image: IntArray, width: Int = w, height: Int = h): FloatArray? {
        val paper = checkNotNull(ReceiptDetector().find(image, width, height))
        return ReceiptCorners.find(image, width, height, paper)
    }

    @Test fun straightIncludesLastRowAndColumn() {
        assertArrayEquals(straight, find(render(straight)), 0f)
    }

    @Test fun recoversBothPerspectiveAndRotation() {
        val rotated = floatArrayOf(108f, 24f, 320f, 69f, 240f, 452f, 28f, 407f)
        for (points in listOf(trapezoid, rotated)) {
            assertArrayEquals(points, find(render(points)), 1f)
        }
    }

    @Test fun guideFollowsTheSlopingEdgesClockwiseFromScreenTopLeft() {
        val image = render(trapezoid)
        val seen = ReceiptDetector().observe(image, w, h)
        fun check(rotation: Int, expected: FloatArray) {
            val guide = checkNotNull(PreviewViewport(w, h, rotation).outline(image, seen))
            val sideways = rotation % 180 != 0
            val points = (0..3).flatMap {
                val p = checkNotNull(guide.map(it, if (sideways) 960f else 720f, if (sideways) 720f else 960f))
                listOf(p.x / 2, p.y / 2)
            }
            assertArrayEquals(expected, points.toFloatArray(), 1f)
        }
        check(0, trapezoid)
        check(90, floatArrayOf(62f, 50f, 428f, 95f, 450f, 268f, 43f, 310f))
        check(180, floatArrayOf(50f, 43f, 310f, 62f, 265f, 428f, 92f, 450f))
        check(270, floatArrayOf(30f, 92f, 437f, 50f, 418f, 310f, 52f, 265f))
    }

    @Test fun guideStaysAtRestWithoutABoundedPrintedSheet() {
        val image = render(straight)
        val seen = ReceiptDetector().observe(image, w, h)
        val viewport = PreviewViewport(w, h, 0)
        assertNull(viewport.outline(image, seen.copy(printed = false)))
        assertNull(viewport.outline(image, seen.copy(clipped = true)))
        assertNull(viewport.outline(image, seen.copy(box = null)))
        assertNull(viewport.outline(image, seen.copy(box = ReceiptDetector.Paper(0, 0, w, h))))
        assertNull(viewport.outline(IntArray(w * h) { 200 }, seen))
    }

    @Test fun movingOneTipInsideTheSameBoxMovesOnlyItsMarker() {
        val viewport = PreviewViewport(w, h, 0)
        for (moved in 0..3) {
            val points = straight.copyOf()
            points[2 * moved] += if (moved == 0 || moved == 3) 38f else -38f
            points[2 * moved + 1] += if (moved < 2) 28f else -28f
            val image = render(points)
            val seen = ReceiptDetector().observe(image, w, h)
            assertEquals(ReceiptDetector.Paper(70, 35, 290, 445), seen.box)
            val guide = checkNotNull(viewport.outline(image, seen))
            for (i in 0..3) {
                val tip = checkNotNull(guide.map(i, w.toFloat(), h.toFloat()))
                assertEquals(points[2 * i], tip.x, 1f)
                assertEquals(points[2 * i + 1], tip.y, 1f)
            }
        }
    }

    @Test fun oneMissingCornerDoesNotMoveTheOtherThreeToTheBoundingBox() {
        val image = render(trapezoid)
        // A diagonal cut hides only the top-left tip.
        for (y in 0 until 190) for (x in 0 until 190 - y) image[y * w + x] = 65
        val seen = ReceiptDetector().observe(image, w, h)
        val guide = checkNotNull(PreviewViewport(w, h, 0).outline(image, seen))
        assertNull(guide.map(0, w.toFloat(), h.toFloat()))
        for (i in 1..3) {
            val tip = checkNotNull(guide.map(i, w.toFloat(), h.toFloat()))
            assertEquals(trapezoid[2 * i], tip.x, 1f)
            assertEquals(trapezoid[2 * i + 1], tip.y, 1f)
        }
    }

    @Test fun bowedSideDoesNotOverrideTheActualTips() {
        val image = render(trapezoid)
        for (y in 125..344) for (x in 25..102) {
            image[y * w + x] = if (x < 32 + y % 30) 65 else 220
        }
        val seen = ReceiptDetector().observe(image, w, h)
        assertNull(ReceiptCorners.find(image, w, h, checkNotNull(seen.box)))
        val guide = checkNotNull(PreviewViewport(w, h, 0).outline(image, seen))
        for (i in 0..3) {
            val tip = checkNotNull(guide.map(i, w.toFloat(), h.toFloat()))
            assertEquals(trapezoid[2 * i], tip.x, 1f)
            assertEquals(trapezoid[2 * i + 1], tip.y, 1f)
        }
    }

    @Test fun landscapeUsesTopLeftFirst() {
        val original = render(trapezoid)
        val rotated = IntArray(original.size) { original[(h - 1 - it % h) * w + it / h] }
        val expected = floatArrayOf(62f, 50f, 428f, 95f, 450f, 268f, 43f, 310f)
        assertArrayEquals(expected, find(rotated, h, w), 1f)
    }

    @Test fun nearbyWhiteSpecksAndMinorEdgeDamageDoNotPullCorners() {
        val pixels = render(trapezoid)
        for (y in 135..176) for (x in 55..103) pixels[y * w + x] = 65
        for (y in 100..400 step 3) pixels[y * w + 62] = 250
        assertArrayEquals(trapezoid, find(pixels), 1f)
    }

    @Test fun rejectsClippedOrUnsupportedBoundaries() {
        val bounds = ReceiptDetector.Paper(70, 35, 290, 445)
        assertNull(ReceiptCorners.find(IntArray(w * h) { 200 }, w, h, bounds))
        assertNull(ReceiptCorners.find(render(straight), w, h, bounds.copy(left = 0)))
        val damaged = render(straight)
        for (y in 35 until 445) for (x in 70 until 70 + y % 41) damaged[y * w + x] = 65
        assertNull(find(damaged))
    }
}
