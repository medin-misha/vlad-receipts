package dev.vlad.receipts

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomBlurTest {
    private val clock = BroadcastFrameClock()

    private suspend fun frame(ms: Long) {
        yield()
        clock.sendFrame(ms * 1_000_000L)
        yield()
    }

    @Test(timeout = 3000)
    fun changesCropAtPeakThenRevealsOverFourHundredMilliseconds() = runBlocking(clock) {
        val blur = ZoomBlur(this)
        val crop = launch { blur.transition() }
        frame(0)
        frame(100)
        assertTrue(blur.amount.value > 0f && blur.amount.value < 1f)
        frame(199)
        assertTrue(crop.isActive)
        frame(200)
        assertTrue(crop.isCompleted)
        assertEquals(1f, blur.amount.value, 0f)
        frame(210) // first frame of the reveal
        frame(410)
        assertTrue(blur.amount.value > 0f && blur.amount.value < 1f)
        frame(610)
        assertEquals(0f, blur.amount.value, 0f)
    }

    @Test(timeout = 3000)
    fun onePulsePerPinchAndImmediateResetOnPause() = runBlocking(clock) {
        val blur = ZoomBlur(this)
        for (ms in 0L..700L step 50) {
            blur.onPinch(ms)
            frame(ms)
        }
        assertEquals(0f, blur.amount.value, 0f)
        blur.onPinch(1200)
        frame(1200)
        frame(1300)
        assertTrue(blur.amount.value > 0f)
        blur.reset().join()
        assertEquals(0f, blur.amount.value, 0f)
    }
}
