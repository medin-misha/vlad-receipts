package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs
import kotlin.math.roundToInt

/** A close-up of a normal receipt still needs just one shot. Measure the paper
 * itself, independent of the sensor orientation and the chosen zoom. */
internal fun Paper.isLongRoll(w: Int, h: Int) =
    left > 0 && top > 0 && right < w && bottom < h &&
        (width * 2 > w || height * 2 > h) &&
        maxOf(width, height) >= 3.5 * minOf(width, height)

/** Meter only on repeated ink with contrast along both axes. Ignore the
 * outside of a coarse mask where a table edge could supply that contrast. */
internal fun Paper.hasDistributedInk(gray: IntArray, w: Int): Boolean {
    val dx = maxOf(2, width / 8)
    val dy = maxOf(2, height / 8)
    val horizontal = width > height
    val strokesX = IntArray(3)
    val strokesY = IntArray(3)
    for (y in top + dy until bottom - dy) for (x in left + dx until right - dx) {
        val band = if (horizontal) (x - left) * 3 / width else (y - top) * 3 / height
        val i = y * w + x
        if (gray[i - 2] - gray[i] >= 22) strokesX[band]++
        if (gray[i - 2 * w] - gray[i] >= 22) strokesY[band]++
    }
    return strokesX.indices.count { minOf(strokesX[it], strokesY[it]) >= 16 } >= 2
}

/** Coordinates refer to the shared CameraX crop. The first target is metered
 * during stabilization. Retries stay within the same third of the paper. */
internal class FocusSweep private constructor(
    val targets: List<FocusTarget>,
    private val start: FocusTarget,
    private val end: FocusTarget,
    val horizontal: Boolean
) {
    // Keep metering local to the selected print within each third.
    val meterSize: Float get() {
        val dx = abs(end.x - start.x)
        val dy = abs(end.y - start.y)
        val length = if (horizontal) dx else dy
        val width = if (horizontal) dy else dx
        return minOf(.10f * length, width / 2).coerceIn(.04f, .12f)
    }

    fun rotated(degrees: Int) = FocusSweep(targets.map { it.rotated(degrees) },
        start.rotated(degrees), end.rotated(degrees), horizontal xor (degrees % 180 != 0))

    fun imagePaper(width: Int, height: Int): Paper {
        if (!horizontal) return paper(width, height)
        val box = paper(height, width)
        return Paper(box.top, box.left, box.bottom, box.right)
    }

    /** In the stacker's coordinates the long axis always runs down the image. */
    fun paper(width: Int, height: Int): Paper {
        val x1 = if (horizontal) start.y else start.x
        val x2 = if (horizontal) end.y else end.x
        val y1 = if (horizontal) start.x else start.y
        val y2 = if (horizontal) end.x else end.y
        return Paper((minOf(x1, x2) * width).roundToInt(), (minOf(y1, y2) * height).roundToInt(),
            (maxOf(x1, x2) * width).roundToInt(), (maxOf(y1, y2) * height).roundToInt())
    }

    suspend fun capture(
        firstLocked: Boolean, active: () -> Boolean, progress: (Int) -> Unit,
        focus: suspend (FocusTarget) -> FocusResult?, expose: suspend () -> Boolean,
        firstPhoto: FocusTarget? = null
    ): Boolean {
        // A roll first detected on the JPEG already has one exposure.
        val covered = firstPhoto?.let { point ->
            targets.minBy { if (horizontal) abs(it.x - point.x) else abs(it.y - point.y) }
        }
        var received = covered != null
        var step = if (received) 1 else 0
        for (target in targets) {
            if (target == covered) continue
            if (!active()) break
            step++
            progress(step)
            if (!firstLocked || step > 1) {
                when (focus(target)) {
                    FocusResult.UNSUPPORTED -> break
                    FocusResult.SUCCESS -> if (!active()) break
                    FocusResult.FAILED, null -> continue
                }
            }
            if (expose()) received = true
        }
        return received
    }

    companion object {
        const val AREAS = 3

        fun plan(
            gray: IntArray, w: Int, h: Int, box: Paper, avoid: FocusTarget? = null, rotation: Int = 0
        ): FocusSweep? {
            if (!box.isLongRoll(w, h)) return null
            // A symbol can span two metering bands. Locate it on the whole sheet.
            val qr = QrRegion.find(gray, w, box)
            val horizontal = box.width > box.height
            val length = maxOf(box.width, box.height)
            // Order in the viewfinder before locking the first point in sensor coordinates.
            val reverse = rotation == 180 || rotation == (if (horizontal) 270 else 90)
            val points = List(AREAS) { step ->
                val index = if (reverse) AREAS - 1 - step else step
                // Search the inner 60% of each third, away from the edges and seams.
                val from = length * (index * 5 + 1) / (AREAS * 5)
                val to = length * (index * 5 + 4) / (AREAS * 5)
                val band = if (horizontal) box.copy(left = box.left + from, right = box.left + to)
                    else box.copy(top = box.top + from, bottom = box.top + to)
                FocusTarget.locate(gray, w, h, band, if (step == 0) avoid else null, preferCenter = false, qr = qr)
            }
            return FocusSweep(points,
                FocusTarget(box.left.toFloat() / w, box.top.toFloat() / h),
                FocusTarget(box.right.toFloat() / w, box.bottom.toFloat() / h), horizontal)
        }
    }
}
