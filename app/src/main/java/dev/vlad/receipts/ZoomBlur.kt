package dev.vlad.receipts

import android.graphics.Bitmap
import android.os.Build
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class ZoomBlur(private val scope: CoroutineScope) {
    private val strength = Animatable(0f)
    val amount = strength.asState()
    private var lastPinch: Long? = null

    // Let CameraX change the crop at peak blur. The reveal runs independently
    // so the analyzer can resume as soon as the new crop is ready.
    suspend fun transition() {
        strength.animateTo(1f, tween(200))
        scope.launch { strength.animateTo(0f, tween(400)) }
    }

    fun onPinch(now: Long) {
        val previous = lastPinch
        lastPinch = now
        // CameraX sends many small ratio changes during a single gesture.
        if (previous == null || now - previous > 250) scope.launch { transition() }
    }

    fun reset() = scope.launch {
        lastPinch = null
        strength.snapTo(0f)
    }
}

@Composable
internal fun ZoomPreview(view: PreviewView, keepAwake: Boolean, amount: State<Float>) {
    val liveBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val preview = Modifier.fillMaxSize()
    AndroidView(factory = { view }, update = { it.keepScreenOn = keepAwake },
        modifier = if (!liveBlur) preview else preview.graphicsLayer {
            val radius = 16.dp.toPx() * amount.value
            renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Clamp) else null
        })
    if (!liveBlur) {
        // Android 10–11 lack RenderEffect. Crossfade a single low-pass copy
        // of the viewfinder, releasing it as soon as the transition ends.
        val visible by remember(amount) { derivedStateOf { amount.value > 0f } }
        if (visible) {
            val image = remember(view) { view.bitmap?.softPreview()?.asImageBitmap() }
            if (image != null) Image(image, contentDescription = null,
                modifier = preview.graphicsLayer { alpha = amount.value },
                contentScale = ContentScale.FillBounds)
        }
    }
}

private fun Bitmap.softPreview(): Bitmap {
    var bitmap = this
    // Repeated 2:1 filtering averages the pixels instead of sampling isolated dots.
    while (minOf(bitmap.width, bitmap.height) > 40) {
        val smaller = bitmap.scale(bitmap.width / 2, bitmap.height / 2, filter = true)
        bitmap.recycle()
        bitmap = smaller
    }
    return bitmap
}
