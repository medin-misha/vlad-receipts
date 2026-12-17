package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ReceiptViewportTest {
    @Test fun majorityTextDirectionCorrectsBothSidewaysOrientations() {
        assertEquals(270, readingRotation(listOf(88.5f, 90f, -90f)))
        assertEquals(90, readingRotation(listOf(-89.6f, -91f, 0f)))
        assertEquals(0, readingRotation(listOf(1f, -3f)))
        assertEquals(180, readingRotation(listOf(-179f, 179f)))
        assertEquals(90, readingRotation(emptyList()))
        assertEquals(0, readingRotation(listOf(Float.NaN), fallback = 0))
        assertEquals(0, readingRotation(listOf(180f, 90f), fallback = 0))
        assertEquals(180, readingRotation(listOf(-179f, 180f, 1f), fallback = 0))
    }

    @Test fun rotatedPaperFitsWidthAndStartsAtTop() {
        for (angle in listOf(90, 270)) {
            val view = ReceiptViewport(400, 800, 2400, 800, angle)
            assertEquals(.5f, view.scale, .001f)
            assertEquals(0f, view.initial().top, .001f)
            assertTrue(view.canScrollVertically)
        }
    }

    @Test fun shortPageIsCenteredAndCannotDrift() {
        val view = ReceiptViewport(400, 800, 800, 1200, 0)
        val p = view.initial()
        assertFalse(view.canScrollVertically)
        assertEquals(100f, p.top, .001f)
        assertEquals(p, view.move(p, 40f, 20f, 1f, 500f, -300f))
    }

    @Test fun longPaperCanReachBothEndsAndFitOnScreen() {
        val view = ReceiptViewport(400, 800, 200, 3200, 0)
        val bottom = view.move(view.initial(), 0f, 0f, 1f, 20f, -8000f)
        assertEquals(-5600f, bottom.top, .001f)
        assertEquals(0f, bottom.left, .001f)
        assertEquals(view.initial(), view.move(bottom, 0f, 0f, 1f, 0f, 9000f))
        val fitted = view.move(bottom, 0f, 0f, .01f, 0f, 0f)
        assertEquals(.125f, fitted.zoom, .001f)
        assertEquals(175f, fitted.left, .001f)
        assertEquals(0f, fitted.top, .001f)
    }

    @Test fun zoomKeepsFocusThenPanStopsAtEdge() {
        val view = ReceiptViewport(400, 800, 400, 800, 180)
        val zoom = view.move(view.initial(), 100f, 300f, 2f, 0f, 0f)
        assertEquals(-100f, zoom.left, .001f)
        assertEquals(-300f, zoom.top, .001f)
        val moved = view.move(zoom, 0f, 0f, 1f, -1000f, 1000f)
        assertEquals(-400f, moved.left, .001f)
        assertEquals(0f, moved.top, .001f)
    }
}
