package dev.vlad.receipts

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun FramingGuide(outline: State<GuideOutline?>) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val direction = LocalLayoutDirection.current
        val insets = WindowInsets.safeDrawing
        // Only the resting guide is inset around the controls. CameraX fills the whole view.
        val rest = with(LocalDensity.current) {
            val left = insets.getLeft(this, direction)
            val right = insets.getRight(this, direction)
            val top = insets.getTop(this)
            val bottom = insets.getBottom(this)
            val landscape = width - left - right > height - top - bottom
            val rail = if (landscape) 92.dp.toPx() else 0f
            Rect(
                left + 26.dp.toPx() + if (direction == LayoutDirection.Rtl) rail else 0f,
                top + 86.dp.toPx(),
                width - right - 26.dp.toPx() - if (direction == LayoutDirection.Ltr) rail else 0f,
                height - bottom - (if (landscape) 84.dp else 180.dp).toPx()
            )
        }
        val minimum = with(LocalDensity.current) { 88.dp.toPx() }
        if (minOf(rest.width, rest.height) < minimum) return@BoxWithConstraints
        // Changes to the window or system bars are layout changes, not detections.
        val corners = key(rest) {
            val home = listOf(rest.topLeft, rest.topRight, rest.bottomRight, rest.bottomLeft)
            List(4) { i ->
                val detected = outline.value?.map(i, width, height)
                // A blink at one corner should not reset the other three.
                val tip by produceState<ReceiptCorners.Vertex?>(null, detected) {
                    if (detected == null) delay(180)
                    value = detected
                }
                val target = tip
                val point = if (target == null) home[i] else Offset(target.x, target.y)
                val slopes = if (target == null) Offset.Zero else Offset(target.horizontalSlope, target.verticalSlope)
                Marker(
                    animateOffsetAsState(point, spring(stiffness = 1100f), label = "Corner $i"),
                    animateOffsetAsState(slopes, spring(stiffness = 1100f), label = "Edges $i"),
                    animateFloatAsState(if (target == null) 1f else 0f, spring(stiffness = 1100f), label = "Bend $i")
                )
            }
        }
        val path = remember { Path() }
        Canvas(Modifier.fillMaxSize()) {
            path.reset()
            for (i in corners.indices) {
                val marker = corners[i]
                val point = marker.position.value
                val slopes = marker.slopes.value
                val horizontal = Offset(1f, slopes.x) * (if (i == 0 || i == 3) 1f else -1f)
                val vertical = Offset(slopes.y, 1f) * (if (i < 2) 1f else -1f)
                val dx = horizontal / horizontal.getDistance()
                val dy = vertical / vertical.getDistance()
                val previous = corners[(i + 3) % 4].position.value - point
                val next = corners[(i + 1) % 4].position.value - point
                val arm = minOf(33.dp.toPx(), minOf(previous.getDistance(), next.getDistance()) * .38f)
                val start = point + dy * arm
                val end = point + dx * arm
                path.moveTo(start.x, start.y)
                // A quadratic curve misses its control point. Touch the paper tip exactly.
                val radius = minOf(15.dp.toPx(), arm / 2) * marker.rounding.value
                if (radius < .5f) {
                    path.lineTo(point.x, point.y)
                } else {
                    val bend = point + dy * radius
                    val turn = point + dx * radius
                    path.lineTo(bend.x, bend.y)
                    path.quadraticTo(point.x, point.y, turn.x, turn.y)
                }
                path.lineTo(end.x, end.y)
            }
            drawPath(path, Color.Black.copy(.24f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, Mint, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private class Marker(val position: State<Offset>, val slopes: State<Offset>, val rounding: State<Float>)
