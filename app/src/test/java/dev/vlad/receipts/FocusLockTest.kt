package dev.vlad.receipts

import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import org.junit.Assert.*
import org.junit.Test

class FocusLockTest {
    private val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(.5f, .5f)

    @Test fun manualAndSpecialModesStillAutoCancel() {
        val action = receiptFocusAction(point)
        assertTrue(action.isAutoCancelEnabled)
        assertEquals(15_000L, action.autoCancelDurationInMillis)
        assertSame(point, action.meteringPointsAf.single())
        assertSame(point, action.meteringPointsAe.single())
    }

    @Test fun autoCaptureCanHoldFocusWithOrWithoutExposureMetering() {
        for (meter in listOf(true, false)) {
            val action = receiptFocusAction(point, hold = true, meterExposure = meter)
            assertFalse(action.isAutoCancelEnabled)
            assertSame(point, action.meteringPointsAf.single())
            assertEquals(meter, action.meteringPointsAe.isNotEmpty())
            assertTrue(action.meteringPointsAwb.isEmpty())
        }
    }
}
