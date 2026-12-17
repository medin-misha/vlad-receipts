package dev.vlad.receipts

import kotlin.math.abs

internal const val QUICK_TEXT_SIZE = 1200
internal enum class OcrInk { COLOR, ENHANCED, BINARY }
internal data class OcrPass(val small: Boolean, val ink: OcrInk)
internal data class OcrPlan(val angles: List<Int>, val faint: Boolean) {
    // Projection finds the line axis. The previous receipt can break a 180° tie.
    fun prefer(previous: Int?): OcrPlan =
        if (previous != null && previous in angles && previous == angles.first() + 180)
            copy(angles = listOf(previous) + (angles - previous)) else this

    fun passes(canReduce: Boolean, filters: Boolean): List<OcrPass> = buildList {
        // Try the most likely orientation at low cost. All fallbacks use the
        // original sample, including plain color for pale or unevenly lit paper.
        val preferred = if (filters && faint) OcrInk.ENHANCED else OcrInk.COLOR
        if (canReduce) add(OcrPass(true, preferred))
        if (filters && faint) add(OcrPass(false, OcrInk.ENHANCED))
        add(OcrPass(false, OcrInk.COLOR))
        if (filters && !faint) add(OcrPass(false, OcrInk.ENHANCED))
        if (filters) add(OcrPass(false, OcrInk.BINARY))
    }
}

// Preserve the pixel budget along the narrow axis of a long roll.
internal fun quickOcrFits(width: Int, height: Int): Boolean =
    maxOf(width, height) > QUICK_TEXT_SIZE && minOf(width, height) * 3 >= maxOf(width, height)

/** Text rows concentrate horizontal transitions in bands with quiet gaps.
 * Measure both axes on a thumbnail, ignoring the outer paper boundary. */
internal fun ocrPlan(gray: IntArray, w: Int, h: Int): OcrPlan {
    val rows = IntArray(h)
    val columns = IntArray(w)
    var strong = 0
    val dx = maxOf(1, w / 20)
    val dy = maxOf(1, h / 20)
    var samples = 0
    for (y in dy until h - dy) for (x in dx until w - dx) {
        val i = y * w + x
        val across = abs(gray[i] - gray[i - 1])
        val down = abs(gray[i] - gray[i - w])
        if (maxOf(across, down) >= 48) strong++
        samples++
        if (across >= 12) rows[y]++
        if (down >= 12) columns[x]++
    }
    // Normalized projection energy. Requiring several transitions suppresses
    // isolated edges and quiet margins on the short side of a receipt.
    fun energy(projection: IntArray, length: Int): Double =
        projection.sumOf { if (it >= 4) it.toDouble() * it else 0.0 } / length
    val horizontal = energy(rows, w)
    val vertical = energy(columns, h)
    // The line axis does not distinguish clockwise from counterclockwise.
    val angles = when {
        vertical > horizontal * 1.3 -> listOf(90, 270, 0, 180)
        w > h -> listOf(0, 90, 270, 180)
        else -> listOf(0, 180)
    }
    // Fewer than 2% strong transitions: prioritize local contrast enhancement.
    val faint = samples > 0 && strong * 50 < samples
    return OcrPlan(angles, faint)
}
