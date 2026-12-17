package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class AdaptiveFocusTest {
    private val focus = AdaptiveFocus()

    private fun band(y: Float, score: Double, soft: Boolean = false) {
        focus.add(.25f, y, score, soft)
        focus.add(.75f, y, score + 1, soft)
    }

    @Test fun clearTextEmptyMarginsAndOneWeakTileDoNotTriggerExtraPhotos() {
        band(.2f, 60.0)
        band(.5f, 58.0)
        focus.add(.25f, .8f, 0.0, false)
        focus.add(.75f, .8f, 20.0, true)
        assertNull(focus.target())
    }

    @Test fun bottomFocusUsesFullFrameCoordinates() {
        band(.2f, 60.0)
        band(.5f, 58.0)
        band(.8f, 32.0)
        val point = checkNotNull(focus.target())
        assertEquals(.25f, point.x, .001f)
        assertEquals(.8f, point.y, .001f)
    }

    @Test fun longRollDetectedOnTheFirstPhotoCanRequestOnlyTheWeakestTarget() {
        band(.2f, 31.0, true)
        band(.5f, 22.0, true)
        band(.8f, 26.0, true)
        assertEquals(.5f, checkNotNull(focus.target()).y, .001f)
    }

    @Test fun bothSeamsRequireWhitespaceNearTheirOwnBoundary() {
        val gaps = { y: Int -> y in 410..420 || y in 780..790 }
        assertEquals(413, focusGap(1200, 400, blank = gaps))
        assertEquals(788, focusGap(1200, 800, blank = gaps))
        assertNull(focusGap(1200, 800) { it in 410..420 })
    }
}
