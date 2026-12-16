package dev.vlad.receipts

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal val Quality.advice: Pair<Int, Int> get() = when (this) {
    Quality.CLEAR -> R.string.photo_clear to R.string.photo_clear_hint
    Quality.BLURRY -> R.string.photo_blurry to R.string.photo_blurry_hint
    Quality.DARK -> R.string.photo_dark to R.string.photo_dark_hint
    Quality.BRIGHT -> R.string.photo_bright to R.string.photo_bright_hint
    Quality.NO_DETAIL -> R.string.photo_detail to R.string.photo_detail_hint
    Quality.CLIPPED -> R.string.incomplete_sheet to R.string.reposition
    Quality.TOO_SMALL -> R.string.photo_small to R.string.photo_small_hint
}

@Composable
fun Review(model: ReceiptsModel, scan: Scan, choosePhoto: () -> Unit) {
    val retry = if (scan.fromCamera) model::back else choosePhoto
    Column(Modifier.fillMaxSize()) {
        Header(if (model.replacing != null) stringResource(R.string.replace_receipt) else stringResource(R.string.review_photo), model::back) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RoundAction(Symbol.Rotate, stringResource(R.string.rotate), { model.rotate(scan) })
                RoundAction(Symbol.Crop, stringResource(R.string.crop), { model.edit(scan) })
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 12.dp)) {
            if (maxWidth > maxHeight) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZoomImage(scan.image, Modifier.weight(1f).fillMaxHeight()) { model.expand(scan) }
                    Spacer(Modifier.width(16.dp))
                    Verdict(model, scan, retry, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                }
            } else {
                Column {
                    ZoomImage(scan.image, Modifier.weight(1f).fillMaxWidth()) { model.expand(scan) }
                    Spacer(Modifier.height(16.dp))
                    Verdict(model, scan, retry, Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * .55f)
                        .verticalScroll(rememberScrollState()))
                }
            }
        }
    }
}

@Composable
private fun Verdict(model: ReceiptsModel, scan: Scan, retry: () -> Unit, modifier: Modifier) {
    val clear = scan.quality == Quality.CLEAR
    val (label, advice) = scan.quality.advice
    val color = if (clear) Pine else Color(0xFF87400E)
    val retryLabel = if (scan.fromCamera) stringResource(R.string.retake) else stringResource(R.string.choose_another)
    Column(modifier) {
        Row(Modifier.fillMaxWidth().background(if (clear) Leaf else Color(0xFFFFEBD3),
            RoundedCornerShape(18.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(if (clear) Symbol.Check else Symbol.Info, color = color)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(label), color = color, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(advice), color = color, fontSize = 14.sp, lineHeight = 19.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        if (clear) {
            Primary(if (model.replacing != null) stringResource(R.string.replace_pdf) else stringResource(R.string.save_pdf), Symbol.Save) { model.save(scan) }
            Secondary(retryLabel, retry)
        } else {
            Primary(retryLabel, if (scan.fromCamera) Symbol.Scan else Symbol.Photo, retry)
            Secondary(stringResource(R.string.crop_photo), { model.edit(scan) }, Symbol.Crop)
        }
    }
}

@Composable
private fun ZoomImage(bitmap: Bitmap, modifier: Modifier, expand: () -> Unit) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    Box(modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xFFE7EAE5))
        .pointerInput(bitmap) {
            detectTapGestures(onTap = { expand() }, onDoubleTap = { point ->
                scale = if (scale == 1f) 2.5f else 1f
                offset = (Offset(size.width / 2f, size.height / 2f) - point) * (scale - 1f)
            })
        }
        .pointerInput(bitmap) {
            detectTransformGestures { center, pan, zoom, _ ->
                val next = (scale * zoom).coerceIn(1f, 6f)
                val pivot = center - Offset(size.width / 2f, size.height / 2f)
                val move = pivot + (offset - pivot) * (next / scale) + pan
                val dx = size.width * (next - 1f) / 2
                val dy = size.height * (next - 1f) / 2
                offset = Offset(move.x.coerceIn(-dx, dx), move.y.coerceIn(-dy, dy))
                scale = next
            }
        }) {
        Image(bitmap.asImageBitmap(), stringResource(R.string.receipt), Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = offset.x
            translationY = offset.y
        })
    }
}

@Composable
fun CropScreen(model: ReceiptsModel, scan: Scan) {
    val image = scan.image
    var first by remember(image) { mutableStateOf(Offset.Zero) }
    var last by remember(image) { mutableStateOf(Offset(1f, 1f)) }
    Column(Modifier.fillMaxSize()) {
        Header(stringResource(R.string.crop_photo), model::back)
        Box(Modifier.fillMaxWidth().weight(1f).background(Night), contentAlignment = Alignment.Center) {
            Box(Modifier.padding(24.dp).aspectRatio(image.width.toFloat() / image.height)) {
                Image(image.asImageBitmap(), stringResource(R.string.receipt), Modifier.matchParentSize())
                Canvas(Modifier.matchParentSize().pointerInput(image) {
                    var left = false
                    var top = false
                    detectDragGestures(onDragStart = { point ->
                        left = point.x < (first.x + last.x) * size.width / 2
                        top = point.y < (first.y + last.y) * size.height / 2
                    }) { change, delta ->
                        change.consume()
                        val dx = delta.x / size.width
                        val dy = delta.y / size.height
                        first = Offset(
                            if (left) (first.x + dx).coerceIn(0f, last.x - .1f) else first.x,
                            if (top) (first.y + dy).coerceIn(0f, last.y - .1f) else first.y
                        )
                        last = Offset(
                            if (!left) (last.x + dx).coerceIn(first.x + .1f, 1f) else last.x,
                            if (!top) (last.y + dy).coerceIn(first.y + .1f, 1f) else last.y
                        )
                    }
                }) {
                    val l = first.x * size.width
                    val t = first.y * size.height
                    val r = last.x * size.width
                    val b = last.y * size.height
                    val dim = Color.Black.copy(.6f)
                    drawRect(dim, size = Size(size.width, t))
                    drawRect(dim, Offset(0f, b), Size(size.width, size.height - b))
                    drawRect(dim, Offset(0f, t), Size(l, b - t))
                    drawRect(dim, Offset(r, t), Size(size.width - r, b - t))
                    drawRect(Mint, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
                    for (x in listOf(l, r)) for (y in listOf(t, b)) {
                        drawCircle(Pine, 11.dp.toPx(), Offset(x, y))
                        drawCircle(Mint, 8.dp.toPx(), Offset(x, y))
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(stringResource(R.string.crop_hint), Modifier.fillMaxWidth().padding(bottom = 14.dp),
                color = Muted, textAlign = TextAlign.Center)
            Primary(stringResource(R.string.apply), Symbol.Check) {
                val x0 = (first.x * image.width).roundToInt().coerceAtMost(image.width - 1)
                val y0 = (first.y * image.height).roundToInt().coerceAtMost(image.height - 1)
                model.crop(scan, Rect(x0, y0,
                    (last.x * image.width).roundToInt().coerceAtLeast(x0 + 1),
                    (last.y * image.height).roundToInt().coerceAtLeast(y0 + 1)))
            }
        }
    }
}
