package dev.vlad.receipts

/** Accumulate evidence on the full frame, independently of the global blur vote. */
internal class AdaptiveFocus {
    private class Band {
        var soft = 0
        var count = 0
        var sum = 0.0
        var target = FocusTarget(.5f, .5f)
        var weakest = Double.MAX_VALUE
    }

    private val bands = Array(3) { Band() }

    fun add(x: Float, y: Float, score: Double, soft: Boolean) {
        if (score <= 0) return
        val band = bands[(y * 3).toInt().coerceIn(0, 2)]
        band.count++
        band.sum += score
        if (soft) band.soft++
        if (score < band.weakest) {
            band.weakest = score
            band.target = FocusTarget(x, y)
        }
    }

    fun target(): FocusTarget? {
        val printed = bands.filter { it.count >= 2 }
        val best = printed.maxOfOrNull { it.sum / it.count } ?: return null
        return printed.filter {
            it.soft >= 2 && it.soft * 4 >= it.count ||
                it.sum / it.count < minOf(40.0, best * .72)
        }.minByOrNull { it.sum / it.count }?.target
    }
}
