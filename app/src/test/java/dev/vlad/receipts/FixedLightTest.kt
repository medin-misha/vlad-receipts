package dev.vlad.receipts

import android.hardware.camera2.CaptureResult
import dev.vlad.receipts.ReceiptDetector.Paper
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class FixedLightTest {
    private class Driver : FixedLight.Driver {
        val commands = mutableListOf<Boolean>()
        lateinit var complete: (Boolean) -> Unit
        var supported = true
        var restored = false
        override fun freeze(color: Boolean, done: (Boolean) -> Unit): Boolean {
            commands.add(color)
            complete = done
            restored = false
            return supported
        }

        override fun restore() { restored = true }
    }

    private val driver = Driver()
    private val controller = FixedLight(driver, Executor { it.run() })
    private val window = ExposureWindow()
    private val box = Paper(0, 0, 32, 32)
    private val gray = IntArray(32 * 32)

    private fun sample(value: Int): Boolean {
        gray.fill(value)
        return window.stable(gray, 32, box)
    }

    private fun freeze() {
        repeat(2) { assertTrue(controller.ready(window, sample(220), 0)) }
        assertFalse(controller.ready(window, sample(220), 150,
            CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.CONTROL_AWB_STATE_CONVERGED))
        assertFalse(controller.locked)
        assertEquals(listOf(true), driver.commands)
    }

    @Test fun holdsAcrossSheetsOnlyAfterBothCommandAndResultConfirm() {
        freeze()
        assertFalse(controller.ready(window, sample(221), 200, CaptureResult.CONTROL_AE_STATE_LOCKED))
        driver.complete(true)
        assertFalse(controller.ready(window, sample(221), 225))
        assertFalse(controller.ready(window, sample(221), 250, CaptureResult.CONTROL_AE_STATE_CONVERGED))
        assertTrue(controller.ready(window, sample(221), 300, CaptureResult.CONTROL_AE_STATE_LOCKED))
        assertTrue(controller.locked)
        window.reset()
        repeat(3) { controller.ready(window, sample(214), 80_000L + it * 70, CaptureResult.CONTROL_AE_STATE_LOCKED) }
        assertTrue(controller.locked)
        assertFalse(driver.restored)
        assertEquals(1, driver.commands.size)
        assertFalse(controller.ready(window, sample(185), 80_400))
        assertFalse(controller.locked)
        assertTrue(driver.restored)
        assertFalse(controller.ready(window, sample(185), 80_450))
        assertEquals(-1, window.level)
    }

    @Test fun noLockForClippingOrUnsettledMetering() {
        repeat(3) { controller.ready(window, sample(255), 50) }
        repeat(3) { controller.ready(window, sample(220), 150, CaptureResult.CONTROL_AE_STATE_SEARCHING) }
        assertTrue(driver.commands.isEmpty())
        assertFalse(controller.ready(window, sample(220), 200,
            CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.CONTROL_AWB_STATE_SEARCHING))
        assertEquals(listOf(false), driver.commands)
    }

    @Test fun unsupportedLockDoesNotBlockNormalMetering() {
        driver.supported = false
        freeze()
        repeat(10) { assertTrue(controller.ready(window, sample(220), 250L + it * 80)) }
        assertEquals(1, driver.commands.size)
        assertFalse(controller.locked)
    }

    @Test fun timeoutRestoresAutomaticExposureAndIgnoresLateSuccess() {
        freeze()
        assertFalse(controller.ready(window, sample(220), 550))
        assertTrue(driver.restored)
        driver.complete(true)
        repeat(10) { controller.ready(window, sample(220), 600L + it * 80) }
        assertFalse(controller.locked)
        assertEquals(1, driver.commands.size)
    }

    @Test fun failedLockRequiresFreshReadingsAndNeverBlocksAutomaticExposure() {
        freeze()
        driver.complete(false)
        assertTrue(driver.restored)
        assertFalse(controller.ready(window, sample(220), 200))
        assertFalse(sample(220))
        assertFalse(sample(220))
        assertTrue(sample(220))
        assertTrue(controller.ready(window, true, 400))
        assertFalse(controller.locked)
        assertEquals(1, driver.commands.size)
    }

    @Test fun darkerPaperCanRecalibrateAndHoldTheNewSetting() {
        freeze()
        driver.complete(true)
        assertTrue(controller.ready(window, sample(220), 250, CaptureResult.CONTROL_AE_STATE_LOCKED))
        assertTrue(controller.locked)
        assertFalse(controller.ready(window, sample(180), 350))
        assertFalse(controller.locked)
        assertTrue(driver.restored)
        repeat(4) { controller.ready(window, sample(195), 400L + it * 80) }
        assertEquals(2, driver.commands.size)
        driver.complete(true)
        assertTrue(controller.ready(window, sample(197), 720))
        assertTrue(controller.locked)
        controller.close()
        assertFalse(controller.locked)
        assertTrue(driver.restored)
    }

    @Test fun repeatedExposureJumpsCannotContinuouslyRelock() {
        freeze()
        assertFalse(controller.ready(window, sample(190), 200))
        repeat(4) { controller.ready(window, sample(190), 250L + it * 80) }
        assertEquals(2, driver.commands.size)
        assertFalse(controller.ready(window, sample(255), 550))
        repeat(10) { controller.ready(window, sample(220), 600L + it * 80) }
        assertEquals(2, driver.commands.size)
        assertTrue(driver.restored)
    }

    @Test fun pauseAndDisposeIgnoreQueuedCommandsAndStaleResults() {
        freeze()
        controller.reset()
        driver.complete(true)
        assertTrue(driver.restored)
        assertFalse(controller.locked)
        val work = ArrayList<Runnable>()
        val delayed = FixedLight(driver, Executor { work.add(it) })
        assertFalse(delayed.ready(window, sample(220), 250))
        delayed.close()
        work.forEach { it.run() }
        assertFalse(delayed.ready(window, sample(220), 350))
        assertEquals(1, driver.commands.size)
    }
}
