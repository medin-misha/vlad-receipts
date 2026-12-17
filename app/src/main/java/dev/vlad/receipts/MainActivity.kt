package dev.vlad.receipts

import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val model: ReceiptsModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            MaterialTheme(colorScheme = ReceiptColors) {
                Surface(Modifier.fillMaxSize()) { ReceiptApp(model) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReceiptApp(model: ReceiptsModel) {
    val current = model.screen
    val context = LocalContext.current
    val notifications = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) model.photo(uri)
    }
    val choosePhoto: () -> Unit = {
        try {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            model.notifyUser(context.getString(R.string.gallery_error))
        }
    }
    LifecycleResumeEffect(Unit) {
        model.refresh()
        model.server.refresh()
        onPauseOrDispose { }
    }
    BackHandler(enabled = current != Screen.Home || model.busy != null) { model.back() }
    LaunchedEffect(model.message) {
        model.message?.let {
            notifications.showSnackbar(it)
            model.notifyUser(null)
        }
    }
    Box(Modifier.fillMaxSize()) {
        val contentInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        val fullscreen = model.server.page == null && (current == Screen.Camera || current is Screen.Document || current is Screen.Photo)
        Box(if (fullscreen) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().windowInsetsPadding(contentInsets)) {
            if (model.server.page != null) ServerScreen(model) else when (current) {
                Screen.Home, Screen.SeriesList, Screen.Clients -> Home(model, choosePhoto)
                is Screen.SeriesDetail -> SeriesDetailScreen(model, current.id)
                Screen.Camera -> CameraScreen(model, choosePhoto)
                is Screen.Review -> Review(model, current.scan, choosePhoto)
                is Screen.Document -> ReceiptViewer(model, current)
                is Screen.Photo -> ReceiptViewer(model, photo = current.scan.image)
            }
        }
        SnackbarHost(notifications, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
            .padding(bottom = 132.dp))
        EdgeGlow(visible = model.signal == CameraSignal.SUCCESS, color = SuccessGreen)
        EdgeGlow(visible = model.signal == CameraSignal.FAILURE, color = FailureRed)
        // The live camera shows progress in its hint and disables its own controls.
        if (current != Screen.Camera) model.busy?.let { status ->
            // Block duplicate taps immediately, but avoid flashing a window for quick edits.
            var showProgress by remember(status) { mutableStateOf(false) }
            LaunchedEffect(status) {
                delay(180)
                showProgress = true
            }
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } }
                .background(if (showProgress) Color.Black.copy(.35f) else Color.Transparent),
                contentAlignment = Alignment.Center) {
                if (showProgress) {
                    Surface(shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                            Spacer(Modifier.width(16.dp))
                            Text(status)
                        }
                    }
                }
            }
        }
    }
}
