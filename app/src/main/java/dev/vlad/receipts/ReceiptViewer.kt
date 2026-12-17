package dev.vlad.receipts

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
internal fun ReceiptViewer(model: ReceiptsModel, document: Screen.Document? = null, photo: Bitmap? = null) {
    ImmersiveMode()
    val pages = document?.pages.orEmpty()
    val pager = rememberPagerState(initialPage = document?.startIndex ?: 0) { pages.size.coerceAtLeast(1) }
    val current = pager.currentPage
    val receipt = pages.getOrNull(current)
    val context = LocalContext.current
    var rotations by rememberSaveable { mutableStateOf(IntArray(pager.pageCount)) }
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(pager.settledPage) {
        controls = true
        delay(2000)
        controls = false
    }

    Box(Modifier.fillMaxSize().background(Night)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), pageSpacing = 8.dp,
            key = { pages.getOrNull(it)?.uri?.toString() ?: "photo" }) { index ->
            val page = pages.getOrNull(index)
            var image by remember(page) { mutableStateOf<Bitmap?>(null) }
            var angle by remember(page) { mutableIntStateOf(0) }
            var failed by remember(page) { mutableStateOf(false) }
            LaunchedEffect(page, photo) {
                try {
                    val bitmap = photo ?: model.preview(checkNotNull(page))
                    angle = try {
                        model.viewingAngle(bitmap)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (bitmap.width > bitmap.height) 90 else 0
                    }
                    image = bitmap
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
            }
            val bitmap = image
            Box(Modifier.fillMaxSize().pointerInput(failed, bitmap) {
                if (bitmap == null) detectTapGestures { controls = !controls }
            }, Alignment.Center) {
                when {
                    failed -> Text(stringResource(R.string.open_receipt_error),
                        Modifier.padding(24.dp), color = Color.White)
                    bitmap == null -> CircularProgressIndicator(color = Mint)
                    else -> {
                        val turn = rotations[index]
                        ReceiptPage(bitmap, (angle + turn) % 360, stringResource(R.string.receipt_number, index + 1)) { controls = !controls }
                    }
                }
            }
        }

        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp), Alignment.TopCenter) {
                Row(Modifier.widthIn(max = 520.dp).fillMaxWidth()
                    .background(Night.copy(alpha = .94f), RoundedCornerShape(22.dp)).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(Symbol.Back, stringResource(R.string.back), model::back, Color.Transparent, Color.White)
                    Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(if (pages.size > 1) stringResource(R.string.receipt_position, current + 1, pages.size) else stringResource(R.string.receipt),
                            color = Color.White, fontWeight = FontWeight.SemiBold)
                        if (receipt != null) Text(receipt.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp, lineHeight = 16.sp, color = Leaf)
                    }
                    RoundAction(Symbol.Rotate, stringResource(R.string.rotate_view), {
                        rotations = rotations.copyOf().apply { set(current, (get(current) + 90) % 360) }
                    }, Color.Transparent, Color.White)
                    if (receipt != null) RoundAction(Symbol.Upload, stringResource(R.string.api_send), {
                        model.server.open(listOf(receipt))
                    }, Color.Transparent, Color.White)
                    if (receipt != null) RoundAction(Symbol.Open, stringResource(R.string.open_with), {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(receipt.uri, receipt.mimeType)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } catch (_: ActivityNotFoundException) {
                            model.notifyUser(context.getString(R.string.viewer_missing))
                        }
                    }, Color.Transparent, Color.White)
                }
            }
        }
    }
}

@Composable
private fun ReceiptPage(bitmap: Bitmap, angle: Int, description: String, onTap: () -> Unit) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val viewport = remember(size, bitmap, angle) {
        ReceiptViewport(size.width.coerceAtLeast(1), size.height.coerceAtLeast(1), image.width, image.height, angle)
    }
    var position by remember(viewport) { mutableStateOf(viewport.initial()) }
    val tap by rememberUpdatedState(onTap)
    Canvas(Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }
        .semantics { contentDescription = description }
        .pointerInput(viewport) {
            detectTapGestures(onTap = { tap() }, onDoubleTap = {
                position = if (position.zoom > 1f) viewport.initial()
                else viewport.move(position, it.x, it.y, 2.5f / position.zoom, 0f, 0f)
            })
        }
        .pointerInput(viewport) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var transforming = false
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    if (!transforming) {
                        val distance = event.changes.first().position - down.position
                        if (event.changes.size > 1) transforming = true
                        else if (distance.getDistance() > viewConfiguration.touchSlop) {
                            // Leave single horizontal drags to the pager at reading size.
                            if (position.zoom <= 1f && (!viewport.canScrollVertically ||
                                    abs(distance.x) >= abs(distance.y))) break
                            transforming = true
                        }
                    }
                    if (transforming) {
                        val center = event.calculateCentroid(useCurrent = false)
                        val pan = event.calculatePan()
                        if (center != Offset.Unspecified) position = viewport.move(position,
                            center.x, center.y, event.calculateZoom(), pan.x, pan.y)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }) {
        val scale = viewport.scale * position.zoom
        val w = if (angle % 180 == 0) image.width else image.height
        val h = if (angle % 180 == 0) image.height else image.width
        withTransform({
            translate(position.left + w * scale / 2, position.top + h * scale / 2)
            rotate(angle.toFloat(), Offset.Zero)
            scale(scale, scale, Offset.Zero)
        }) {
            drawImage(image, topLeft = Offset(-image.width / 2f, -image.height / 2f))
        }
    }
}
