package dev.vlad.receipts

/** Long edge of the automatic capture before cropping, in pixels. */
internal fun captureSide(width: Int, height: Int, heapBytes: Long): Int {
    require(width > 0 && height > 0 && heapBytes > 0)
    val longer = maxOf(width, height)
    val shorter = minOf(width, height)

    // Reserve half for CameraX, JPEGs, OCR and the rest of the app. At peak we may
    // hold the source and output as both Bitmap and Mat, plus the best shot so far.
    val pixelBudget = heapBytes / 2 / (5 * 4)
    var low = 1
    var high = minOf(longer, 4096)
    while (low < high) {
        val side = (low + high + 1) / 2
        // Round up so rounding the decoder's target size cannot exceed the budget.
        val other = (side.toLong() * shorter + longer - 1) / longer
        if (side * other <= pixelBudget) low = side else high = side - 1
    }
    return low
}
