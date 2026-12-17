package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

internal class ExposureWindow {
    private val histogram = IntArray(256)
    private var older = -1
    private var freshNeeded = 3
    private var heldSamples = 0
    private var lastHeld = 0L
    private var focusedCount = 0
    private var alternating = 0
    var level = -1
        private set
    var lockable = false
        private set

    fun reset() {
        older = -1
        level = -1
        freshNeeded = 3
        heldSamples = 0
        lastHeld = 0L
        focusedCount = 0
        alternating = 0
        lockable = false
    }

    /** A converged window during AF can supply one sample, never the final two. */
    fun stable(
        gray: IntArray, w: Int, box: Paper, focused: Boolean = true, allowFlicker: Boolean = false,
        heldTimestamp: Long = 0L
    ): Boolean {
        val current = paperLevel(gray, w, box)
        // Check the whole range so a gradual exposure adjustment still delays capture.
        val low = minOf(older, level, current)
        val high = maxOf(older, level, current)
        val steady = low >= 0 && high - low <= 8
        // Some lights alternate between two levels indefinitely. Require five
        // focused samples (A B A B A), never a drift or a single flash.
        focusedCount = if (focused && lockable) focusedCount + 1 else 0
        alternating = if (focusedCount >= 3 && low >= 128 && high <= 245 &&
            high - low in 9..16 && abs(current - older) <= 3) alternating + 1 else 0
        older = level
        level = current
        freshNeeded = when {
            focused -> (freshNeeded - 1).coerceAtLeast(0)
            steady -> 2
            else -> 3
        }
        // The request frame counts only if both physical locks were already
        // present and confirmed again on the next two focused frames.
        heldSamples = if (heldTimestamp > lastHeld) heldSamples + 1 else 0
        lastHeld = heldTimestamp
        if (heldSamples >= 3 && steady && freshNeeded == 1) return true
        return freshNeeded == 0 && (steady || (allowFlicker && alternating >= 3))
    }

    fun matches(reference: Int) = lockable && abs(level - reference) <= 16

    private fun paperLevel(gray: IntArray, w: Int, box: Paper): Int {
        val dx = box.width / 10
        val dy = box.height / 10
        histogram.fill(0)
        var count = 0
        for (y in box.top + dy until box.bottom - dy step 3) {
            for (x in box.left + dx until box.right - dx step 3) {
                histogram[gray[y * w + x]]++
                count++
            }
        }
        // The upper quartile tracks the paper even with dark ink and small highlights.
        var brighter = 0
        var clipped = 0
        for (level in 255 downTo 0) {
            brighter += histogram[level]
            if (level >= 249) clipped += histogram[level]
            if (brighter > count / 4) {
                // Keep automatic exposure for dark stock and heavily clipped highlights.
                lockable = level in 128..245 && clipped * 10 <= count
                return level
            }
        }
        lockable = false
        return -1
    }
}
