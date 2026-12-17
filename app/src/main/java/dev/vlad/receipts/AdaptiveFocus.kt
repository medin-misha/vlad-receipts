package dev.vlad.receipts

/** Accumulate evidence on the rectified sheet, independently of the global blur vote. */
internal class AdaptiveFocus(private val corners: FloatArray) {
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

    fun targets(): List<FocusTarget> {
        val printed = bands.filter { it.count >= 2 }
        val best = printed.maxOfOrNull { it.sum / it.count } ?: return emptyList()
        return printed.filter {
            it.soft >= 2 && it.soft * 4 >= it.count ||
                it.sum / it.count < minOf(40.0, best * .72)
        }.sortedBy { it.sum / it.count }.take(2).map {
            // Corners are normalized in the upright JPEG, in PreviewView orientation.
            val (x, y) = it.target
            fun project(i: Int) = (1 - y) * ((1 - x) * corners[i] + x * corners[i + 2]) +
                y * ((1 - x) * corners[i + 6] + x * corners[i + 4])
            FocusTarget(project(0), project(1))
        }
    }
}
