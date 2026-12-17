package dev.vlad.receipts

internal class StabilityWindow {
    private var start = 0L
    private var rapidStart = 0L
    private var last = -1L

    fun ready(now: Long, steady: Boolean, tripod: Boolean = false): Boolean {
        // The current frame becomes the baseline for the next comparison.
        val gap = now - last
        if (!steady || last < 0 || gap !in 1L..400L) start = now
        // A sparse preview may satisfy the normal window, but never fast-track
        // a single pair of frames. Tripod reuse must be valid at shutter time.
        if (!steady || last < 0 || gap !in 1L..150L) rapidStart = now
        last = now
        return now - start >= 450L || (tripod && now - rapidStart >= 180L)
    }

    fun reset() {
        last = -1L
    }
}
