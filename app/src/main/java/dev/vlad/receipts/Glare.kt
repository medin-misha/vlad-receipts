package dev.vlad.receipts

/** Frame luminance at the same scale as Sharpness.check. */
internal fun localGlare(
    gray: IntArray, w: Int, h: Int, region: ReceiptDetector.Paper = ReceiptDetector.Paper(0, 0, w, h)
): Boolean {
    require(gray.size == w * h)
    val side = (maxOf(w, h) / 60).coerceAtLeast(8)
    val area = side * side
    val cols = region.width / side
    val rows = region.height / side
    val clipped = BooleanArray(cols * rows)
    val printed = BooleanArray(cols * rows)
    for (row in 0 until rows) for (col in 0 until cols) {
        var white = 0
        var paper = 0
        var ink = 0
        for (y in row * side until (row + 1) * side) {
            val start = (region.top + y) * w + region.left + col * side
            for (p in start until start + side) {
                when (gray[p]) {
                    in 249..255 -> white++
                    in 150..235 -> paper++
                    in 0..125 -> ink++
                }
            }
        }
        val i = row * cols + col
        clipped[i] = white * 20 >= area * 19 && ink * 100 < area
        // Measure the paper separately so dark letters cannot lower a white page's level.
        printed[i] = paper * 2 >= area && ink * 25 >= area
    }

    fun nearbyPrint(x: Int, y: Int, dx: Int, dy: Int): Boolean {
        for (d in 2..8) {
            val col = x + d * dx
            val row = y + d * dy
            if (col !in 0 until cols || row !in 0 until rows) break
            if (printed[row * cols + col]) return true
        }
        return false
    }

    // A clipped patch must interrupt print in both directions. Exclude margins and gutters.
    for (y in 2 until rows - 2) for (x in 2 until cols - 2) {
        val i = y * cols + x
        if (clipped[i] && clipped[i - 1] && clipped[i + 1] && clipped[i - cols] && clipped[i + cols] &&
            nearbyPrint(x, y, -1, 0) && nearbyPrint(x, y, 1, 0) &&
            nearbyPrint(x, y, 0, -1) && nearbyPrint(x, y, 0, 1)) return true
    }
    return false
}
