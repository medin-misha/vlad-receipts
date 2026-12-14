package dev.vlad.receipts

import org.junit.Assert.assertArrayEquals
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
