package dev.vlad.receipts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
import java.util.concurrent.Executors
import kotlinx.coroutines.delay

private class PendingShot(val automatic: Boolean, val pipeline: ShotPipeline?)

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
            Header(stringResource(R.string.scan), model::back)
            Column(Modifier.weight(1f).padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Glyph(Symbol.Scan, Modifier.size(56.dp), Pine)
                Spacer(Modifier.height(20.dp))
                Text(if (allowed) stringResource(R.string.camera_unavailable) else stringResource(R.string.camera_permission),
                    fontSize = 21.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(if (allowed) stringResource(R.string.camera_unavailable_hint)
                    else stringResource(R.string.camera_permission_hint),
                    color = Muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                if (allowed) {
                    Primary(stringResource(R.string.retry), Symbol.Rotate) { failed = false }
                } else {
                    Primary(stringResource(R.string.settings), Symbol.Open) {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            "package:${context.packageName}".toUri()))
                    }
                }
                Secondary(stringResource(R.string.choose_photo), choosePhoto, Symbol.Photo)
            }
        }
        else -> Viewfinder(model, choosePhoto) {
            failed = true
            if (model.autoPhoto) model.captureFailed(true, context.getString(R.string.camera_unavailable))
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
    val tripod = remember(camera) { TripodFocus() }
    // On a rejected photo the camera may have reported a successful lock anyway.
    // Keep only the last point, in sensor coordinates, for the next analyzer.
    var lastShotTarget by remember(camera, model.mode, model.autoPhoto) {
        mutableStateOf<FocusTarget?>(null)
    }
    val view = remember(camera) { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
        controller = camera
    } }
    var ready by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingShot?>(null) }
    var switching by remember { mutableStateOf<TorchCommand?>(null) }
    var modes by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    var flashAvailable by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(AutoShutter.State.SEARCHING) }
    var resumed by remember { mutableStateOf(false) }
    var attached by remember { mutableStateOf(false) }
    val analyzerThread = remember { Executors.newSingleThreadExecutor() }
    val mode = model.mode
    val sections = mode == CaptureMode.LONG
    val stack = mode == CaptureMode.STACK
    val auto = sections || (!stack && model.autoPhoto)
    val manualTorch = remember(camera) { TorchSession(automatic = false) }
    val autoTorch = remember(camera, auto) { TorchSession(automatic = true) }
    val torch = if (auto) autoTorch else manualTorch
    val lightChange = torch.needsChange(flashAvailable, light)
    val lens = remember(camera) { LensMonitor() }
    val analyzer = remember(camera) { ReceiptAnalyzer(lens) }
    val fixedLight = remember(camera, light, mode, auto, resumed) { FixedLight(camera, context.mainExecutor) }
    DisposableEffect(fixedLight) { onDispose { fixedLight.close() } }
    val previous = model.previousPreview
    val confirming = model.showingConfirmation
    val busy = pending != null || model.busy != null || switching != null
    val blocked = busy || lightChange || modes || discarding
    val canShoot = ready && !blocked
    // Auto capture owns the focus sequence, including retries and both exposures.
    SideEffect { camera.isTapToFocusEnabled = !auto && !blocked }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose {
            resumed = false
            switching = null
            pending?.pipeline?.cancel()
            pending = null
            tripod.reset()
            camera.cameraControl?.cancelFocusAndMetering()
        }
    }

    DisposableEffect(camera, owner) {
        attached = true
        val torchObserver = Observer<Int> {
            light = it == TorchState.ON
            if (switching?.finished(light) == true) switching = null
        }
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
            pending?.pipeline?.cancel()
            camera.clearImageAnalysisAnalyzer()
            camera.torchState.removeObserver(torchObserver)
            camera.unbind()
            analyzerThread.shutdown()
        }
    }

    LaunchedEffect(pending) {
        val shot = pending ?: return@LaunchedEffect
        delay(if (shot.automatic || stack) 16_000 else 10_000)
        if (pending === shot) {
            shot.pipeline?.cancel()
            pending = null
            tripod.reset()
            camera.cameraControl?.cancelFocusAndMetering()
            model.captureFailed(shot.automatic, context.getString(R.string.camera_timeout))
        }
    }

    fun shoot(preview: PreviewSample? = null, timing: CaptureClock? = null, held: Boolean = false) {
        val automatic = preview != null
        if (!attached || !ready || pending != null || model.busy != null ||
            model.screen != Screen.Camera || switching != null || torch.needsChange(flashAvailable, light) ||
            modes || discarding ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (automatic && ((!sections && !model.autoPhoto) || model.signal == CameraSignal.FAILURE)) return
        model.endConfirmation()
        val pipeline = if (automatic && mode == CaptureMode.NORMAL) model.startAutoBurst() else null
        val shot = PendingShot(automatic, pipeline)
        pending = shot
        val active = { attached && pending === shot && resumed && model.screen == Screen.Camera && model.mode == mode }
        val done: (List<ByteArray>) -> Unit = { frames ->
            pending = null
            if (stack && frames.isEmpty()) model.captureFailed(false, context.getString(R.string.stack_focus_error))
            else if (frames.isEmpty()) model.captureFailed(automatic)
            else model.capture(frames, preview)
        }
        when {
            pipeline != null -> {
                val clock = checkNotNull(timing)
                clock.requested(SystemClock.elapsedRealtime(), held, fixedLight.locked)
                takeAutoBurst(camera, context.mainExecutor, active, pipeline, clock) {
                    clock.received(SystemClock.elapsedRealtime())
                    pending = null
                    model.capture(emptyList(), preview, pipeline, clock)
                }
            }
            stack -> takeFocusPair(camera, view, active, done)
            else -> takeBurst(camera, context.mainExecutor, if (automatic) 2 else 1, active, done)
        }
    }

    // Torch state can change before the future is complete, or reset when use cases rebind.
    LaunchedEffect(ready, resumed, torch, lightChange, busy) {
        if (!ready || !resumed || busy || !lightChange) return@LaunchedEffect
        val token = TorchCommand(torch.wanted)
        switching = token
        fun complete(success: Boolean) {
            if (switching !== token || !attached || !resumed) return
            if (success) {
                token.acknowledged = true
                if (!token.finished(light)) return
            } else {
                torch.wanted = light
                model.notifyUser(context.getString(R.string.torch_error))
            }
            switching = null
        }
        try {
            val future = camera.enableTorch(token.desired)
            future.addListener({
                complete(runCatching { future.get() }.isSuccess)
            }, context.mainExecutor)
        } catch (_: RuntimeException) {
            complete(false)
        }
    }

    LaunchedEffect(switching) {
        val token = switching ?: return@LaunchedEffect
        delay(4000)
        if (switching === token) {
            switching = null
            torch.wanted = light
            model.notifyUser(context.getString(R.string.torch_error))
        }
    }

    fun exitMode() {
        if (pending != null) return
        if (model.parts > 0) discarding = true else model.back()
    }
    BackHandler(enabled = mode != CaptureMode.NORMAL) { if (!busy) exitMode() }
    if (modes) CaptureModes(model.timings, { modes = false }) {
        modes = false
        if (OpenCvRuntime.available) model.changeMode(it)
        else model.notifyUser(context.getString(R.string.mode_unavailable))
    }
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        title = { Text(stringResource(R.string.discard_title)) },
        text = { Text(stringResource(R.string.discard_body)) },
        dismissButton = { TextButton({ discarding = false }) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton({
            discarding = false
            model.changeMode(CaptureMode.NORMAL)
        }) { Text(stringResource(R.string.discard)) } }
    )

    // Keep the use case bound through capture; pause only analysis while the shutter is busy.
    LaunchedEffect(light, auto, model.signal, model.sessionCount) {
        if (model.signal != null && model.signal != CameraSignal.FAILURE) lastShotTarget = null
        if (model.signal == CameraSignal.SUCCESS) tripod.confirm()
        if (model.signal == CameraSignal.FAILURE || !auto) {
            fixedLight.reset()
            tripod.reset()
            camera.cameraControl?.cancelFocusAndMetering()
        }
    }
    LaunchedEffect(camera, light, mode) {
        tripod.reset()
        camera.cameraControl?.cancelFocusAndMetering()
    }
    DisposableEffect(camera, ready, auto) {
        if (ready) {
            try {
                camera.setEnabledUseCases(CameraController.IMAGE_CAPTURE or
                    (if (auto) CameraController.IMAGE_ANALYSIS else 0))
            } catch (_: RuntimeException) {
                if (sections) model.changeMode(CaptureMode.NORMAL)
                model.changeAutoPhoto(false)
                model.captureFailed(true, context.getString(R.string.auto_unavailable))
            }
        }
        onDispose { }
    }
    // Never unbind the analysis use case between sheets. Changing a banner, the
    // counter or a glow must not throw away the first stable frames of the next slip.
    DisposableEffect(camera, auto, ready, resumed, mode) {
        val listen = auto && ready && resumed
        val stopLens = if (listen) lens.attach(camera.cameraInfo, context.mainExecutor) else null
        if (listen) camera.setImageAnalysisAnalyzer(analyzerThread, analyzer)
        onDispose {
            stopLens?.invoke()
            if (listen) camera.clearImageAnalysisAnalyzer()
        }
    }
    val analyzing = auto && resumed && ready && !blocked && model.signal != CameraSignal.FAILURE
    DisposableEffect(analyzer, analyzing, previous, fixedLight) {
        var active = analyzing
        var outstanding: FocusRequest? = null
        status = AutoShutter.State.SEARCHING
        if (active) {
            analyzer.run = AnalysisRun(previous, sections, lastShotTarget, fixedLight.takeUnless { sections }) {
                update, sample, request, rotation, reading, clock ->
                context.mainExecutor.execute {
                    if (active && attached && resumed && pending == null && (sections || model.autoPhoto) &&
                        model.mode == mode && model.previousPreview === previous) {
                        status = update
                        val newFocus = outstanding !== request
                        outstanding = request
                        if (newFocus && request != null) {
                            if (request.pass == FocusPass.TEXT) model.endConfirmation()
                            val target = request.target.rotated(rotation)
                            if (request.pass == FocusPass.CONTINUOUS) {
                                tripod.reset()
                                camera.cameraControl?.cancelFocusAndMetering()
                            } else if (!sections && request.pass == FocusPass.TEXT &&
                                tripod.reuse(request.frame, rotation, SystemClock.elapsedRealtime(),
                                    reading.focused, reading.moving, reading.distance)) {
                                request.reused = true
                                request.result = FocusResult.SUCCESS
                            } else {
                                tripod.reset()
                                request.dispatched = SystemClock.elapsedRealtime()
                                focusReceipt(camera, view, target,
                                    hold = !sections && request.pass != FocusPass.SEARCH,
                                    meterExposure = !fixedLight.locked) { result ->
                                    if (active && outstanding === request) {
                                        request.result = result
                                        if (BuildConfig.DEBUG) android.util.Log.d("ReceiptTiming",
                                            "AF $result in ${SystemClock.elapsedRealtime() - request.started} ms")
                                    }
                                }
                            }
                        }
                        if (update == AutoShutter.State.REMOVED) model.receiptRemoved()
                        if (update == AutoShutter.State.CAPTURE && sample != null && request != null) {
                            lastShotTarget = request.target
                            if (!sections && !request.reused && (request.result == FocusResult.SUCCESS ||
                                    request.metadataConfirmed)) {
                                tripod.remember(request.measured, rotation, request.started, reading.distance)
                            }
                            shoot(sample, clock, request.reused)
                        }
                    }
                }
            }
        }
        onDispose {
            active = false
            analyzer.run = null
        }
    }
    val hint = when {
        switching != null || lightChange -> stringResource(R.string.adjusting_exposure)
        busy -> model.busy ?: stringResource(R.string.capturing)
        model.replacing != null -> stringResource(R.string.replace_hint)
        stack -> stringResource(R.string.stack_hint)
        !auto -> stringResource(R.string.frame_receipt)
        model.signal == CameraSignal.FAILURE -> stringResource(R.string.check_focus)
        status == AutoShutter.State.STEADY -> stringResource(R.string.hold_still)
        status == AutoShutter.State.FOCUSING -> stringResource(R.string.focusing_receipt)
        status == AutoShutter.State.EXPOSURE -> stringResource(R.string.adjusting_exposure)
        sections && model.parts > 0 -> stringResource(R.string.advance_receipt, model.parts)
        sections -> stringResource(R.string.first_part)
        status == AutoShutter.State.REPOSITION -> stringResource(R.string.reposition)
        model.sessionCount > 0 -> stringResource(R.string.next_receipt)
        else -> stringResource(R.string.looking_for_receipt)
    }
    val controlSurface = Color.Black.copy(alpha = .55f)
    val shutter = @Composable {
        Box(Modifier.size(78.dp).background(Color.Black.copy(.24f), CircleShape)
            .border(3.dp, Color.White, CircleShape)
            .clip(CircleShape).clickable(enabled = canShoot, role = Role.Button) { shoot() }
            .semantics { contentDescription = context.getString(R.string.take_photo) }
            .padding(7.dp).background(if (canShoot) Color.White else Muted, CircleShape),
            contentAlignment = Alignment.Center) {
            if (pending != null) CircularProgressIndicator(color = Mint)
        }
    }
    Box(Modifier.fillMaxSize().background(Night)) {
        LivePreview(view, ready, auto && resumed)
        // Keep only controls clear of the display cutout. The image extends under it.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            val landscape = maxWidth > maxHeight
            val controlsWidth = maxWidth
            val rail = if (landscape) 92.dp else 0.dp
            FramingGuide(Modifier.fillMaxSize().padding(
                start = 10.dp, top = 70.dp, end = 10.dp + rail,
                bottom = if (landscape) 68.dp else 164.dp
            ))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val count = model.sessionCount
                val showModes = mode == CaptureMode.NORMAL && model.replacing == null
                val compact = showModes && (controlsWidth < 368.dp || count >= 100)
                val done = count > 0 && model.replacing == null && mode == CaptureMode.NORMAL
                RoundAction(if (done) Symbol.Check else Symbol.Close,
                    if (done) stringResource(R.string.finish_batch) else stringResource(R.string.close), { if (!busy) exitMode() },
                    if (done) Mint else controlSurface, if (done) Night else Color.White)
                Spacer(Modifier.width(8.dp))
                Row(Modifier.background(controlSurface, CircleShape)
                    .semantics(mergeDescendants = true) {
                        contentDescription = context.getString(R.string.batch_count, count)
                    }
                    .heightIn(min = 44.dp).padding(horizontal = if (compact) 8.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (controlsWidth >= 312.dp) {
                        Glyph(Symbol.Stack, Modifier.size(19.dp), Mint)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(if (compact) count.toString() else pdfCount(count), color = Color.White, fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp, maxLines = 1)
                }
                if (showModes) {
                    Spacer(Modifier.width(6.dp))
                    RoundAction(Symbol.More, stringResource(R.string.more_modes),
                        { if (!blocked) modes = true }, controlSurface, Color.White)
                }
                Spacer(Modifier.weight(1f))
                if (sections || stack) {
                    val review = sections && model.parts > 0
                    Text(stringResource(if (review) R.string.review_parts else if (stack) R.string.stack_title else R.string.long_title),
                        Modifier.clip(CircleShape).background(if (review) Mint else controlSurface)
                            .clickable(enabled = review && !blocked, role = Role.Button) { model.reviewParts() }
                            .padding(14.dp), color = if (review) Ink else Color.White, fontWeight = FontWeight.SemiBold)
                } else if (model.replacing != null) {
                    Text(stringResource(R.string.retaking), Modifier.background(controlSurface, CircleShape).padding(14.dp),
                        color = Color.White, fontWeight = FontWeight.SemiBold)
                } else Row(Modifier.clip(CircleShape).background(controlSurface)
                    .toggleable(value = auto, enabled = !blocked, role = Role.Checkbox,
                        onValueChange = model::changeAutoPhoto)
                    .heightIn(min = 48.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = auto, onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = Mint, checkmarkColor = Night,
                            uncheckedColor = Color.White))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.auto_capture), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
            }
            Box(Modifier.align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                .padding(bottom = if (landscape) 0.dp else 8.dp)) { shutter() }
            if (mode == CaptureMode.NORMAL) Box(Modifier.align(Alignment.BottomStart).padding(
                start = if (landscape) 0.dp else 18.dp, bottom = if (landscape) 0.dp else 23.dp)) {
                RoundAction(Symbol.Photo, stringResource(R.string.choose_photo), { if (!blocked) choosePhoto() },
                    controlSurface, Color.White)
            }
            if (flashAvailable) {
                Box(Modifier.align(Alignment.BottomEnd).padding(
                    end = if (landscape) 0.dp else 18.dp, bottom = if (landscape) 0.dp else 23.dp)) {
                    RoundAction(Symbol.Flash, if (light) stringResource(R.string.flashlight_off) else stringResource(R.string.flashlight_on),
                        { if (!blocked) torch.wanted = !light },
                        if (light) Mint else controlSurface, if (light) Ink else Color.White)
                }
            }
            val hintPosition = Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = if (landscape) 60.dp else 0.dp, vertical = if (landscape) 4.dp else 0.dp)
                .padding(bottom = if (landscape) 0.dp else 106.dp)
            if ((auto && confirming && !busy) || model.signal == CameraSignal.MANUAL_SAVE) {
                Row(hintPosition.background(Pine, RoundedCornerShape(20.dp))
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).background(Mint, CircleShape), contentAlignment = Alignment.Center) {
                        Glyph(Symbol.Check, color = Pine)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.receipt_saved), color = Color.White, fontWeight = FontWeight.Bold,
                            fontSize = 16.sp)
                        Text(stringResource(R.string.ready_for_next),
                            color = Leaf, fontSize = 14.sp)
                    }
                }
            } else if (auto && !sections && canShoot && previous != null &&
                (status == AutoShutter.State.WAITING || model.signal == CameraSignal.DUPLICATE)) {
                Column(hintPosition.background(controlSurface, RoundedCornerShape(20.dp))
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.duplicate_receipt), color = Color.White, fontSize = 15.sp)
                    Text(stringResource(R.string.new_receipt), Modifier.clip(CircleShape)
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
private fun LivePreview(view: PreviewView, ready: Boolean, keepAwake: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(factory = { view }, update = { it.keepScreenOn = keepAwake }, modifier = Modifier.fillMaxSize())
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

@Composable
private fun CaptureModes(timings: CaptureTimings?, dismiss: () -> Unit, select: (CaptureMode) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.more_modes)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (mode in listOf(CaptureMode.LONG, CaptureMode.STACK)) {
                    val long = mode == CaptureMode.LONG
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Paper)
                        .clickable(role = Role.Button) { select(mode) }.padding(16.dp)) {
                        Text(stringResource(if (long) R.string.long_title else R.string.stack_title),
                            color = Pine, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(if (long) R.string.long_description else R.string.stack_description), color = Ink)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                if (timings != null) {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.timing_title), fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.timing_summary, timings.request, timings.total),
                        color = Pine, fontWeight = FontWeight.SemiBold)
                    val started = timings.firstFrame?.let { stringResource(R.string.timing_ms, it) }
                        ?: stringResource(R.string.timing_unknown)
                    Text(stringResource(R.string.timing_steps, timings.finding, timings.focusing,
                        timings.exposure, started, timings.burst, timings.selection, timings.reading, timings.saving),
                        fontSize = 14.sp, lineHeight = 20.sp)
                    Text(stringResource(R.string.timing_mode, timings.attempts,
                        stringResource(if (timings.reused) R.string.timing_held else R.string.timing_auto),
                        stringResource(if (timings.fixedLight) R.string.timing_held else R.string.timing_auto)),
                        color = Muted, fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
