package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

internal class ExposureWindow {
    private val histogram = IntArray(256)
    private var older = -1
    private var freshNeeded = 3
    var level = -1
        private set
    var lockable = false
        private set

    fun reset() {
        older = -1
        level = -1
        freshNeeded = 3
        lockable = false
    }

    /** A converged window during AF can supply one sample, never the final two. */
    fun stable(gray: IntArray, w: Int, box: Paper, focused: Boolean = true): Boolean {
        val current = paperLevel(gray, w, box)
        // Check the whole range so a gradual exposure adjustment still delays capture.
        val low = minOf(older, level, current)
        val steady = low >= 0 && maxOf(older, level, current) - low <= 8
        older = level
        level = current
        freshNeeded = when {
            focused -> (freshNeeded - 1).coerceAtLeast(0)
            steady -> 2
            else -> 3
        }
        return steady && freshNeeded == 0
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
