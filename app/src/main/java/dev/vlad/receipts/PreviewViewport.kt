package dev.vlad.receipts

/** ImageAnalysis and PreviewView share the controller's cropped viewport. Rotate
 * its coordinates before applying FILL_CENTER to the entire edge-to-edge view. */
internal data class PreviewViewport(val width: Int, val height: Int, val rotation: Int) {
    fun map(point: FocusTarget, viewWidth: Float, viewHeight: Float): FocusTarget {
        val upright = point.rotated(rotation)
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) height else width
        val h = if (sideways) width else height
        val scale = maxOf(viewWidth / w, viewHeight / h)
        return FocusTarget(viewWidth / 2 + (upright.x - .5f) * w * scale,
            viewHeight / 2 + (upright.y - .5f) * h * scale)
    }

    fun corner(x: Int, y: Int) = FocusTarget(x.toFloat() / width, y.toFloat() / height)
}

/** Sensor corners run clockwise from the sensor's top left. Start at the
 * screen's top left so the four guides never cross during a rotation. */
internal data class GuideOutline(val viewport: PreviewViewport, val points: List<ReceiptCorners.Vertex?>) {
    fun map(index: Int, width: Float, height: Float): ReceiptCorners.Vertex? {
        val sensorIndex = (index - viewport.rotation / 90).mod(4)
        val tip = points[sensorIndex] ?: return null
        val p = viewport.map(FocusTarget(tip.x / viewport.width, tip.y / viewport.height), width, height)
        return if (viewport.rotation % 180 == 0) tip.copy(x = p.x, y = p.y)
            else ReceiptCorners.Vertex(p.x, p.y, -tip.verticalSlope, -tip.horizontalSlope)
    }
}

internal fun PreviewViewport.outline(gray: IntArray, seen: ReceiptDetector.Observation): GuideOutline? {
    val box = seen.focusArea ?: seen.box ?: return null
    // A mask alone or text alone provides no paper boundary.
    if (!seen.printed || seen.clipped || box.width == width && box.height == height) return null
    if (seen.focusArea != null) {
        // For a verified roll with an uncertain outline, show the metering area.
        // Mixing individual tips with the resting guide would distort the frame.
        fun tip(x: Int, y: Int) = ReceiptCorners.Vertex(x.toFloat(), y.toFloat(), 0f, 0f)
        return GuideOutline(this, listOf(tip(box.left, box.top), tip(box.right, box.top),
            tip(box.right, box.bottom), tip(box.left, box.bottom)))
    }
    val points = ReceiptCorners.guideVertices(gray, width, height, box) ?: return null
    return GuideOutline(this, points)
}
