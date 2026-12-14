package dev.vlad.receipts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.TorchState
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.delay

private class PendingShot(val automatic: Boolean)

@Composable
fun CameraScreen(model: ReceiptsModel, choosePhoto: () -> Unit) {
    val context = LocalContext.current
    fun hasPermission() = context.checkSelfPermission(Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

    var allowed by remember { mutableStateOf(hasPermission()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
    }
    LifecycleResumeEffect(Unit) {
        allowed = hasPermission()
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        if (!allowed && !requested) {
            requested = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    when {
        !allowed || failed -> Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Header("Сканирование", model::back)
            Column(Modifier.weight(1f).padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Glyph(Symbol.Scan, Modifier.size(56.dp), Pine)
                Spacer(Modifier.height(20.dp))
                Text(if (allowed) "Камера недоступна" else "Нужен доступ к камере",
                    fontSize = 21.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(if (allowed) "Закройте другие приложения, которые используют камеру, или выберите снимок."
                    else "Разрешите съёмку в настройках или выберите готовый снимок из галереи.",
                    color = Muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                if (allowed) {
                    Primary("Повторить", Symbol.Rotate) { failed = false }
                } else {
                    Primary("Настройки", Symbol.Open) {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            "package:${context.packageName}".toUri()))
                    }
                }
                Secondary("Выбрать из галереи", choosePhoto, Symbol.Photo)
            }
        }
        else -> Viewfinder(model, choosePhoto) {
            failed = true
            if (model.autoPhoto) model.captureFailed(true, "Камера недоступна")
        }
    }
}

@Composable
internal fun ImmersiveMode() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previous = bars?.systemBarsBehavior
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            if (previous != null) bars.systemBarsBehavior = previous
            bars?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun Viewfinder(model: ReceiptsModel, choosePhoto: () -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    ImmersiveMode()
    val camera = remember { LifecycleCameraController(context).apply {
        setEnabledUseCases(CameraController.IMAGE_CAPTURE)
        imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
    } }
    var ready by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingShot?>(null) }
    var light by remember { mutableStateOf(false) }
    var flashAvailable by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(AutoShutter.State.SEARCHING) }
    var resumed by remember { mutableStateOf(false) }
    var attached by remember { mutableStateOf(false) }
    val analyzerThread = remember { Executors.newSingleThreadExecutor() }
    val auto = model.autoPhoto
    val step = model.batchStep
    val previous = model.previousPreview
    val confirming = model.showingConfirmation
    val blocked = pending != null || model.busy != null
    val canShoot = ready && !blocked && !confirming
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }

    DisposableEffect(camera, owner) {
        attached = true
        val torchObserver = Observer<Int> { light = it == TorchState.ON }
        camera.torchState.observe(owner, torchObserver)
        val init = camera.initializationFuture
        init.addListener({
            if (attached) {
                try {
                    init.get()
                    camera.bindToLifecycle(owner)
                    flashAvailable = camera.cameraInfo?.hasFlashUnit() == true
                    ready = true
                } catch (_: Exception) {
                    onFailure()
                }
            }
        }, context.mainExecutor)
        onDispose {
            attached = false
            camera.clearImageAnalysisAnalyzer()
            camera.torchState.removeObserver(torchObserver)
            camera.unbind()
            analyzerThread.shutdown()
        }
    }

    LaunchedEffect(pending) {
        val shot = pending ?: return@LaunchedEffect
        delay(10_000)
        if (pending === shot) {
            pending = null
            model.captureFailed(shot.automatic, "Камера не ответила. Измените положение телефона и повторите.")
        }
    }

    fun shoot(preview: PreviewSample? = null) {
        val automatic = preview != null
        if (!attached || !ready || pending != null || model.busy != null || model.showingConfirmation ||
            model.screen != Screen.Camera ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (automatic && (!model.autoPhoto || model.signal != null)) return
        val shot = PendingShot(automatic)
        pending = shot
        val buffer = ByteArrayOutputStream()
        fun error() {
            if (!attached || pending !== shot) return
            pending = null
            model.captureFailed(automatic)
        }
        try {
            camera.takePicture(ImageCapture.OutputFileOptions.Builder(buffer).build(), context.mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        if (!attached || pending !== shot) return
                        pending = null
                        model.capture(buffer, preview)
                    }
                    override fun onError(exception: ImageCaptureException) = error()
                })
        } catch (_: RuntimeException) {
            error()
        }
    }


    // Keep the use case bound through capture; pause only analysis while the shutter is busy.
    DisposableEffect(camera, ready, auto) {
        if (ready) {
            try {
                camera.setEnabledUseCases(CameraController.IMAGE_CAPTURE or
                    (if (auto) CameraController.IMAGE_ANALYSIS else 0))
            } catch (_: RuntimeException) {
                model.changeAutoPhoto(false)
                model.captureFailed(true, "Автофото недоступно. Нажмите кнопку съёмки вручную.")
            }
        }
        onDispose { }
    }
    // A clear gap can disambiguate identical slips, but is never required to rearm.
    val analyzing = auto && resumed && ready && !blocked &&
        (if (confirming) previous != null else model.signal == null)
    LaunchedEffect(analyzing, step) {
        if (analyzing && step == BatchStep.FIRST) {
            delay(3200)
            if (status == AutoShutter.State.SEARCHING) status = AutoShutter.State.REPOSITION
        }
    }
    DisposableEffect(camera, analyzing, step, previous) {
        var active = analyzing
        status = AutoShutter.State.SEARCHING
        if (active) {
            camera.setImageAnalysisAnalyzer(analyzerThread, ReceiptAnalyzer(step, previous) { update, sample ->
                context.mainExecutor.execute {
                    if (active && attached && pending == null && model.batchStep == step &&
                        model.previousPreview === previous) {
                        status = update
                        if (update == AutoShutter.State.REMOVED) model.receiptRemoved()
                        if (update == AutoShutter.State.CAPTURE && sample != null) shoot(sample)
                    }
                }
            })
        }
        onDispose {
            active = false
            camera.clearImageAnalysisAnalyzer()
        }
    }
    val hint = when {
        blocked -> model.busy ?: "Снимаем…"
        model.replacing != null -> "Старый PDF останется до подтверждения замены"
        !auto -> "Поместите чек целиком в кадр"
        model.signal == CameraSignal.FAILURE -> "Проверьте освещение и фокус"
        status == AutoShutter.State.REPOSITION -> "Покажите весь чек и коснитесь текста для фокусировки"
        step == BatchStep.NEXT -> "Положите следующий чек"
        else -> "Ищем чек в кадре…"
    }
    val controlSurface = Color.Black.copy(alpha = .55f)
    val shutter = @Composable {
        Box(Modifier.size(78.dp).background(Color.Black.copy(.24f), CircleShape)
            .border(3.dp, Color.White, CircleShape)
            .clip(CircleShape).clickable(enabled = canShoot, role = Role.Button) { shoot() }
            .semantics { contentDescription = "Сделать снимок" }
            .padding(7.dp).background(if (canShoot) Color.White else Muted, CircleShape),
            contentAlignment = Alignment.Center) {
            if (pending != null) CircularProgressIndicator(color = Mint)
        }
    }
    Box(Modifier.fillMaxSize().background(Night)) {
        LivePreview(camera, ready, auto && resumed)
        // Keep only controls clear of the display cutout. The image extends under it.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            val landscape = maxWidth > maxHeight
            val rail = if (landscape) 92.dp else 0.dp
            FramingGuide(Modifier.fillMaxSize().padding(
                start = 10.dp, top = 70.dp, end = 10.dp + rail,
                bottom = if (landscape) 68.dp else 164.dp
            ))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val count = model.sessionCount
                val done = count > 0 && model.replacing == null
                RoundAction(if (done) Symbol.Check else Symbol.Close,
                    if (done) "Завершить серию" else "Закрыть", model::back,
                    if (done) Mint else controlSurface, if (done) Night else Color.White)
                Spacer(Modifier.width(8.dp))
                Row(Modifier.background(controlSurface, CircleShape)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Чеков в серии: $count"
                    }
                    .heightIn(min = 44.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Symbol.Stack, Modifier.size(19.dp), Mint)
                    Spacer(Modifier.width(5.dp))
                    Text("$count PDF", color = Color.White, fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp, maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                if (model.replacing != null) {
                    Text("Пересъёмка", Modifier.background(controlSurface, CircleShape).padding(14.dp),
                        color = Color.White, fontWeight = FontWeight.SemiBold)
                } else Row(Modifier.clip(CircleShape).background(controlSurface)
                    .toggleable(value = auto, enabled = !blocked, role = Role.Checkbox,
                        onValueChange = model::changeAutoPhoto)
                    .heightIn(min = 48.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = auto, onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = Mint, checkmarkColor = Night,
                            uncheckedColor = Color.White))
                    Spacer(Modifier.width(10.dp))
                    Text("Автофото", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                }
            }
            Box(Modifier.align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                .padding(bottom = if (landscape) 0.dp else 8.dp)) { shutter() }
            Box(Modifier.align(Alignment.BottomStart).padding(
                start = if (landscape) 0.dp else 18.dp, bottom = if (landscape) 0.dp else 23.dp)) {
                RoundAction(Symbol.Photo, "Выбрать из галереи", { if (!blocked) choosePhoto() },
                    controlSurface, Color.White)
            }
            if (flashAvailable) {
                Box(Modifier.align(Alignment.BottomEnd).padding(
                    end = if (landscape) 0.dp else 18.dp, bottom = if (landscape) 0.dp else 23.dp)) {
                    RoundAction(Symbol.Flash, if (light) "Выключить фонарик" else "Включить фонарик",
                        { camera.enableTorch(!light) },
                        if (light) Mint else controlSurface, if (light) Ink else Color.White)
                }
            }
            val hintPosition = Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = if (landscape) 60.dp else 0.dp, vertical = if (landscape) 4.dp else 0.dp)
                .padding(bottom = if (landscape) 0.dp else 106.dp)
            if ((auto && confirming) || model.signal == CameraSignal.MANUAL_SAVE) {
                Row(hintPosition.background(Pine, RoundedCornerShape(20.dp))
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).background(Mint, CircleShape), contentAlignment = Alignment.Center) {
                        Glyph(Symbol.Check, color = Pine)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Чек сохранён в PDF", color = Color.White, fontWeight = FontWeight.Bold,
                            fontSize = 16.sp)
                        Text("Можно положить следующий чек",
                            color = Leaf, fontSize = 14.sp)
                    }
                }
            } else if (auto && canShoot && previous != null &&
                (status == AutoShutter.State.WAITING || model.signal == CameraSignal.DUPLICATE)) {
                Column(hintPosition.background(controlSurface, RoundedCornerShape(20.dp))
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Похожий чек уже сохранён", color = Color.White, fontSize = 15.sp)
                    Text("Это новый чек", Modifier.clip(CircleShape)
                        .clickable(role = Role.Button) { model.receiptRemoved() }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                        color = Mint, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            } else {
                Text(hint, hintPosition.background(controlSurface, RoundedCornerShape(22.dp))
                    .padding(16.dp, 10.dp), color = Color.White, fontSize = 15.sp,
                    lineHeight = 19.sp, textAlign = TextAlign.Center)
            }
        }
        EdgeGlow(visible = analyzing && status == AutoShutter.State.REPOSITION, color = FailureRed)
    }
}

@Composable
private fun LivePreview(camera: LifecycleCameraController, ready: Boolean, keepAwake: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(factory = {
            PreviewView(it).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                controller = camera
            }
        }, update = { it.keepScreenOn = keepAwake }, modifier = Modifier.fillMaxSize())
        if (!ready) CircularProgressIndicator(color = Mint)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(.27f), .19f to Color.Transparent,
            .70f to Color.Transparent, 1f to Color.Black.copy(.42f)
        )))
    }
}

@Composable
private fun FramingGuide(modifier: Modifier) {
    Canvas(modifier) {
        if (size.minDimension < 88.dp.toPx()) return@Canvas
        val radius = 15.dp.toPx()
        val arm = 33.dp.toPx()
        val corner = Path().apply {
            moveTo(0f, arm)
            lineTo(0f, radius)
            quadraticTo(0f, 0f, radius, 0f)
            lineTo(arm, 0f)
        }
        repeat(4) { i ->
            scale(if (i % 2 == 0) 1f else -1f, if (i < 2) 1f else -1f) {
                drawPath(corner, Color.Black.copy(.24f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
                drawPath(corner, Mint, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}
