package dev.vlad.receipts

internal class RetryDelay {
    private var delayMs = INITIAL_MS

    fun next(): Long {
        val current = delayMs
        delayMs = (current + current / 2).coerceAtMost(4_000L)
        return current
    }

    fun reset() {
        delayMs = INITIAL_MS
    }

    private companion object {
        const val INITIAL_MS = 1_200L
    }
}
