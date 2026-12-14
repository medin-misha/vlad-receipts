package dev.vlad.receipts

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp

private val SoftGlowEasing = CubicBezierEasing(.42f, 0f, .58f, 1f)

/** Matching radial and linear gradients keep the corners round without bright overlap. */
@Composable
fun EdgeGlow(visible: Boolean, color: Color) {
    val warning = color == FailureRed
    val opacity by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (warning) tween(if (visible) 400 else 330, easing = SoftGlowEasing)
            else tween(if (visible) 140 else 330),
        label = "Camera feedback"
    )
    if (opacity <= 0f) return
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val fullDepth = minOf(46.dp.toPx().toInt().toFloat(), size.minDimension / 2)
        // Keep the outside edge fixed while the warning spreads inwards.
        val depth = if (warning) (fullDepth * (.10f + .90f * opacity)).coerceAtLeast(1f) else fullDepth
        val shades = listOf(.98f, .78f, .55f, .35f, .21f, .11f, .05f, .014f, 0f)
            .map { color.copy(alpha = it) }
        val vertical = Brush.verticalGradient(shades, endY = depth)
        val horizontal = Brush.horizontalGradient(shades, endX = depth)
        val corner = Brush.radialGradient(shades.asReversed(), Offset(depth, depth), depth)
        val topSize = Size(size.width - 2 * depth, depth)
        val sideSize = Size(depth, size.height - 2 * depth)
        onDrawBehind {
            for (i in 0..3) {
                val flipX = i % 2 != 0
                val flipY = i >= 2
                scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f) {
                    if (!flipX) drawRect(vertical, Offset(depth, 0f), topSize, alpha = opacity)
                    if (!flipY) drawRect(horizontal, Offset(0f, depth), sideSize, alpha = opacity)
                    drawRect(corner, size = Size(depth, depth), alpha = opacity)
                }
            }
        }
    })
}
