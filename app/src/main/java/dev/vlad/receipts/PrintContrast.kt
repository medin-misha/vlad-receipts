package dev.vlad.receipts

/** Both samples must be light to avoid darkening the table at a paper edge. */
private fun IntArray.across(index: Int, step: Int) = minOf(this[index - step], this[index + step])

/** Enhance dark strokes in an ARGB strip. Leave a [radius] margin for overlap. */
internal fun enhancePrint(
    pixels: IntArray, gray: IntArray, width: Int, height: Int, radius: Int
) {
    pixels.copyInto(gray, endIndex = width * height)
    gray.toLumaInPlace()
    val vertical = radius * width
    for (y in radius until height - radius) {
        for (x in radius until width - radius) {
            val i = y * width + x
            val axes = maxOf(gray.across(i, radius), gray.across(i, vertical))
            val diagonals = maxOf(gray.across(i, vertical - radius), gray.across(i, vertical + radius))
            val paper = maxOf(axes, diagonals)
            val contrast = paper - gray[i]
            if (contrast < 8 || paper < 96) continue

            val color = pixels[i]
            val red = color shr 16 and 255
            val green = color shr 8 and 255
            val blue = color and 255
            val darkest = minOf(red, green, blue)
            if (maxOf(red, green, blue) - darkest > 48) continue

            // Add 25% of the local difference, tapering near black. Equal RGB
            // offsets retain the colour cast without clipping a channel.
            val drop = minOf((contrast + 2) / 4, darkest / 3)
            pixels[i] = color - drop * 0x010101
        }
    }
}
