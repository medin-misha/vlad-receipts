package dev.vlad.receipts

import kotlin.math.min
import kotlin.math.roundToInt

/** ML Kit reports the text direction in source coordinates, in clockwise degrees. */
internal fun readingRotation(angles: List<Float>, fallback: Int = 90): Int {
    val votes = IntArray(4)
    for (angle in angles) {
        if (angle.isFinite()) votes[(-angle / 90f).roundToInt().mod(4)]++
    }
    val best = votes.indices.maxBy { votes[it] }
    return if (votes[best] * 2 > votes.sum()) best * 90 else fallback
}

/** Positions in screen pixels. Width fit is the reading size, including for very tall paper. */
internal class ReceiptViewport(
    private val width: Int, private val height: Int,
    imageWidth: Int, imageHeight: Int, angle: Int
) {
    private val sideways = angle % 180 != 0
    val scale = width.toFloat() / if (sideways) imageHeight else imageWidth
    private val paperHeight = scale * if (sideways) imageWidth else imageHeight
    private val minZoom = min(1f, height / paperHeight)
    val canScrollVertically = paperHeight > height

    data class Position(val zoom: Float, val left: Float, val top: Float)

    private fun bound(start: Float, space: Float): Float =
        if (space >= 0) space / 2 else start.coerceIn(space, 0f)

    fun initial() = Position(1f, 0f, bound(0f, height - paperHeight))

    fun move(p: Position, focusX: Float, focusY: Float, factor: Float, dx: Float, dy: Float): Position {
        val zoom = (p.zoom * factor).coerceIn(minZoom, 6f)
        val ratio = zoom / p.zoom
        return Position(zoom,
            bound(focusX + (p.left - focusX) * ratio + dx, width * (1f - zoom)),
            bound(focusY + (p.top - focusY) * ratio + dy, height - paperHeight * zoom))
    }
}
