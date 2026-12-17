package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class AdaptiveFocusTest {
    private val focus = AdaptiveFocus(floatArrayOf(.2f, .1f, .8f, .1f, .8f, .9f, .2f, .9f))

    private fun band(y: Float, score: Double, soft: Boolean = false) {
        focus.add(.25f, y, score, soft)
        focus.add(.75f, y, score + 1, soft)
    }

    @Test fun clearTextEmptyMarginsAndOneWeakTileDoNotTriggerExtraPhotos() {
        band(.2f, 60.0)
        band(.5f, 58.0)
        focus.add(.25f, .8f, 0.0, false)
        focus.add(.75f, .8f, 20.0, true)
        assertTrue(focus.targets().isEmpty())
    }

    @Test fun bottomFocusUsesSheetCoordinatesInsteadOfFullFrameThirds() {
        band(.2f, 60.0)
        band(.5f, 58.0)
        band(.8f, 32.0)
        val point = focus.targets().single()
        assertEquals(.35f, point.x, .001f)
        assertEquals(.74f, point.y, .001f)
    }

    @Test fun atMostTwoExtraPhotosStartingAtTheWeakestText() {
        band(.2f, 31.0, true)
        band(.5f, 22.0, true)
        band(.8f, 26.0, true)
        val targets = focus.targets()
        assertEquals(2, targets.size)
        assertEquals(.5f, targets[0].y, .001f)
        assertEquals(.74f, targets[1].y, .001f)
    }

    @Test fun bothSeamsRequireWhitespaceNearTheirOwnBoundary() {
        val gaps = { y: Int -> y in 410..420 || y in 780..790 }
        assertEquals(413, focusGap(1200, 400, gaps))
        assertEquals(788, focusGap(1200, 800, gaps))
        assertNull(focusGap(1200, 800) { it in 410..420 })
    }
}
