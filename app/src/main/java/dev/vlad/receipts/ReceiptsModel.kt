package dev.vlad.receipts

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.core.graphics.scale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object SeriesList : Screen
    data object Clients : Screen
    data class SeriesDetail(val id: String) : Screen
    data object Camera : Screen
    data class Review(val scan: Scan) : Screen
    data class Document(val pages: List<Receipt>, val startIndex: Int, val origin: Screen) : Screen
    data class Photo(val scan: Scan) : Screen
}

enum class CameraSignal { SUCCESS, FAILURE, DUPLICATE, MANUAL_SAVE }

class ReceiptsModel(application: Application) : AndroidViewModel(application) {
    private fun text(@StringRes id: Int) = getApplication<Application>().getString(id)
    private val resolver = application.contentResolver
    internal val server = ServerModel(application, viewModelScope)
    private val store = ReceiptStore(resolver)
    private val seriesStore = SeriesStore(application, store)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val archive = Dispatchers.IO.limitedParallelism(1)
    private var activeSeries: ReceiptSeries? = null
    private var cameraOrigin: Screen = Screen.Home
    var replacing by mutableStateOf<SeriesItem?>(null)
        private set
    var series by mutableStateOf<List<ReceiptSeries>>(emptyList())
        private set
    private val recognizer = ReceiptRecognizer(viewModelScope)
    private var refreshJob: Job? = null
    private val preferences = application.getSharedPreferences("camera", Application.MODE_PRIVATE)
    private val audio = application.getSystemService(AudioManager::class.java)
    private var shutterSound: SoundPool? = null
    private var clickId = 0
    private var signalJob: Job? = null
    private val retry = RetryDelay()

    private val longReceipt = LongReceipt()
    internal var mode by mutableStateOf(CaptureMode.NORMAL)
        private set
    var parts by mutableIntStateOf(0)
        private set
    internal var debugOverlay by mutableStateOf(preferences.getBoolean("debugOverlay", false))
        private set
    internal val debugSessions = CameraDebugSessions(SystemClock::elapsedRealtime)

    private fun updateDebugSession() {
        debugSessions.enable(activeSeries != null && debugOverlay && autoPhoto && mode == CaptureMode.NORMAL)
    }

    internal fun changeDebugOverlay(enabled: Boolean) {
        debugOverlay = enabled
        updateDebugSession()
        preferences.edit().putBoolean("debugOverlay", enabled).apply()
    }

    var autoPhoto by mutableStateOf(preferences.getBoolean("autoPhoto", false))
        private set
    var signal by mutableStateOf<CameraSignal?>(null)
        private set
    var previousPreview by mutableStateOf<PreviewSample?>(null)
        private set
    private var lastReceipt: ReceiptText.Signature? = null
    var sessionCount by mutableIntStateOf(0)
        private set
    var showingConfirmation by mutableStateOf(false)
        private set
    internal var lastSaveMs by mutableStateOf<Long?>(null)
        private set
    internal var timings by mutableStateOf<CaptureTimings?>(null)
        private set

    var receipts by mutableStateOf<List<Receipt>?>(null)
        private set
    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        // Camera, review and the gallery picker share the same batch. While it
        // is open, only successful saves advance its local counter.
        if (activeSeries != null) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                val (files, groups) = withContext(archive) {
                    val files = store.list()
                    files to seriesStore.list(files)
                }
                receipts = files
                series = groups
                val detail = screen as? Screen.SeriesDetail
                if (detail != null && groups.none { it.id == detail.id }) screen = Screen.SeriesList
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                if (receipts == null) receipts = emptyList()
                val detail = screen as? Screen.SeriesDetail
                if (detail != null && series.none { it.id == detail.id }) screen = Screen.SeriesList
                message = text(R.string.list_error)
            }
        }
    }

    private var lastReadAngle: Int? = null

    private fun resetFeedback() {
        lastReadAngle = null
        lastSaveMs = null
        retry.reset()
        signalJob?.cancel()
        signal = null
        showingConfirmation = false
        receiptRemoved()
    }

    fun showSeries() { screen = Screen.SeriesList }

    fun showClients() { screen = Screen.Clients }

    fun showSeries(series: ReceiptSeries) { screen = Screen.SeriesDetail(series.id) }

    fun camera() = resumeSeries(ReceiptSeries.start(
        preferences.getBoolean("autoPhoto", false), text(R.string.default_batch)
    ))

    fun resumeSeries(series: ReceiptSeries, replace: SeriesItem? = null) {
        if (busy != null) return
        refreshJob?.cancel()
        refreshJob = null
        message = null
        resetFeedback()
        cameraOrigin = screen
        activeSeries = series
        replacing = replace
        sessionCount = series.items.size
        autoPhoto = replace == null && series.auto
        screen = Screen.Camera
        updateDebugSession()
        if (autoPhoto) prepareAutoCapture()
    }

    internal fun changeMode(target: CaptureMode) {
        if (busy != null || replacing != null || mode == target) return
        resetFeedback()
        message = null
        mode = target
        updateDebugSession()
        longReceipt.clear()
        parts = 0
    }

    fun reviewParts() {
        if (busy != null || mode != CaptureMode.LONG) return
        val image = longReceipt.finish() ?: return
        parts = 0
        resetFeedback()
        // Each section passed its own quality check before it was joined.
        process(text(R.string.checking), text(R.string.photo_error)) {
            Screen.Review(cameraReview(Scan(image, Quality.CLEAR, true)))
        }
    }

    private fun finishCamera() {
        val active = checkNotNull(activeSeries)
        message = null
        // Do not offer "Continue batch" on an old snapshot while loading
        // appended receipts or replacing a file that may no longer exist.
        if (sessionCount > 0) {
            receipts = null
            series = emptyList()
        }
        screen = if (sessionCount > 0) Screen.SeriesDetail(active.id) else cameraOrigin
        resetFeedback()
        activeSeries = null
        updateDebugSession()
        replacing = null
        mode = CaptureMode.NORMAL
        parts = 0
        longReceipt.clear()
        sessionCount = 0
        refresh()
    }

    fun changeAutoPhoto(enabled: Boolean) {
        val active = activeSeries ?: return
        if (replacing != null) return
        autoPhoto = enabled
        updateDebugSession()
        activeSeries = active.copy(auto = enabled)
        resetFeedback()
        preferences.edit().putBoolean("autoPhoto", enabled).apply()
        if (enabled) prepareAutoCapture()
        if (sessionCount > 0) viewModelScope.launch {
            try {
                withContext(archive) { seriesStore.mode(active.id, enabled) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = text(R.string.mode_error)
            }
        }
    }

    // Dismiss only the banner. A new sheet still has to pass the OCR duplicate check.
    internal fun endConfirmation() {
        if (!showingConfirmation) return
        signalJob?.cancel()
        showingConfirmation = false
        signal = null
    }

    fun receiptRemoved() {
        endConfirmation()
        previousPreview = null
        lastReceipt = null
        if (signal == CameraSignal.DUPLICATE) {
            signalJob?.cancel()
            signal = null
        }
    }

    private fun prepareAutoCapture() {
        recognizer.warmUp()
        if (shutterSound != null) return
        // Initialize the native library alongside camera startup, before the first matching pair.
        viewModelScope.launch(Dispatchers.Default) { OpenCvRuntime.available }
        shutterSound = runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attributes).build().apply {
                clickId = load(getApplication<Application>(), R.raw.receipt_click, 1)
            }
        }.getOrNull()
    }

    private fun indicate(result: CameraSignal) {
        signalJob?.cancel()
        signal = result
        if (result != CameraSignal.FAILURE) retry.reset()
        showingConfirmation = result == CameraSignal.SUCCESS
        if (result == CameraSignal.SUCCESS) lastSaveMs = SystemClock.elapsedRealtime()
        if (showingConfirmation) runCatching {
            // SoundPool applies this gain on top of the user's media volume.
            if (audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL && clickId != 0) {
                shutterSound?.play(clickId, 0.25f, 0.25f, 1, 0, 1f)
            }
        }
        signalJob = viewModelScope.launch {
            // Visual feedback has no effect on the analyzer's readiness.
            if (result == CameraSignal.SUCCESS) launch {
                delay(3_000L)
                showingConfirmation = false
            }
            delay(when (result) {
                CameraSignal.SUCCESS -> 1100L
                CameraSignal.FAILURE -> retry.next()
                else -> 1800L
            })
            signal = null
        }
    }

    fun captureFailed(automatic: Boolean, @StringRes reason: Int = R.string.capture_error) {
        if (screen != Screen.Camera) return
        debugSessions.current?.record("FAILURE ${text(reason)}")
        if (automatic) indicate(CameraSignal.FAILURE)
        message = text(reason)
    }

    override fun onCleared() {
        shutterSound?.release()
        super.onCleared()
    }
    fun notifyUser(text: String?) { message = text }

    fun back() {
        if (busy != null) return
        when (val current = screen) {
            Screen.Camera -> if (mode == CaptureMode.NORMAL) finishCamera() else changeMode(CaptureMode.NORMAL)
            is Screen.Photo -> screen = Screen.Review(current.scan)
            is Screen.Review -> screen = if (activeSeries != null) Screen.Camera else Screen.Home
            is Screen.Document -> screen = current.origin
            is Screen.SeriesDetail -> showSeries()
            else -> screen = Screen.Home
        }
    }

    fun photo(uri: Uri) = process(text(R.string.checking), text(R.string.photo_error)) {
        Screen.Review(Scan.decode(ImageDecoder.createSource(resolver, uri), fromCamera = false).forReview())
    }

    private suspend fun recognize(image: Bitmap): ReceiptText.Signature? {
        return withContext(Dispatchers.IO) {
            val client = recognizer.value
            // Recognized text stays in memory.
            val rotations = if (image.width > image.height) listOf(0, 90, 270) else listOf(0)
            rotations.firstNotNullOfOrNull { rotation ->
                val result = Tasks.await(client.process(InputImage.fromBitmap(image, rotation)))
                ReceiptText.signature(result.textBlocks.flatMap { block -> block.lines.map { it.text } })
            }
        }
    }

    internal fun startBurst(sweep: FocusSweep?) =
        ShotPipeline(viewModelScope, sweep = sweep, debug = debugSessions.current)

    internal fun capture(
        frames: List<ByteBuffer>, preview: PreviewSample?, pipeline: ShotPipeline? = null,
        timing: CaptureClock? = null
    ) {
        val active = activeSeries
        if (screen != Screen.Camera || busy != null || active == null) {
            pipeline?.cancel()
            return
        }
        val automatic = preview != null
        val debug = debugSessions.current
        busy = text(if (pipeline != null || frames.size > 1) R.string.selecting_photo else R.string.checking)
        message = null
        viewModelScope.launch {
            var temporary: Scan? = null
            try {
                if (mode == CaptureMode.STACK) {
                    val (pair, merged) = withContext(Dispatchers.Default) { focusPair(frames) }
                    screen = Screen.Review(withContext(Dispatchers.Default) { cameraReview(pair) })
                    message = text(if (merged) R.string.stack_merged else R.string.stack_single)
                    return@launch
                }
                if (mode == CaptureMode.LONG) {
                    val error = withContext(Dispatchers.Default) { appendSection(frames) }
                    if (error != null) captureFailed(automatic, error)
                    else {
                        retry.reset()
                        previousPreview = preview
                        parts = longReceipt.count
                    }
                    return@launch
                }
                val scan = pipeline?.finish() ?: withContext(Dispatchers.Default) {
                    bestShot(frames) { bytes ->
                        val source = ImageDecoder.createSource(bytes.duplicate())
                        Scan.decode(source, fromCamera = true, automatic = automatic)
                    }
                }
                if (automatic) temporary = scan
                if (!automatic) {
                    scan.takeAnalysis()?.close()
                    screen = Screen.Review(withContext(Dispatchers.Default) { cameraReview(scan) })
                } else if (scan.quality != Quality.CLEAR) {
                    if (scan.quality == Quality.BLURRY) debug?.record("Blur: ${scan.blurSource ?: "detail"}")
                    val hint = if (scan.quality == Quality.BLURRY) R.string.auto_blurry_hint
                        else scan.quality.advice.second
                    captureFailed(true, hint)
                } else {
                    timing?.reading(SystemClock.elapsedRealtime())
                    busy = text(R.string.recognizing)
                    val previousAngle = lastReadAngle
                    val result = try {
                        saveAutomatic(
                            archive, lastReceipt,
                            read = {
                                withContext(Dispatchers.Default) {
                                    readAutomatic(scan, recognizer.value, debug, previousAngle)
                                }
                            },
                            write = { approval ->
                                val photo = scan.automaticPhoto(approval, debug)
                                try {
                                    seriesStore.save(photo, active, null, expectedRotation = previousAngle ?: 0) {
                                        approval()
                                        checkNotNull(scan.readAngle)
                                    }
                                } finally {
                                    if (photo !== scan.image) photo.recycle()
                                }
                            },
                            accepted = {
                                // Only the remaining file write counts after the OCR interval.
                                timing?.saving(SystemClock.elapsedRealtime())
                                busy = text(R.string.saving_photo)
                            }
                        )
                    } catch (blur: BlurredText) {
                        debug?.record("Blur: OCR critical lines")
                        captureFailed(true, R.string.auto_blurry_hint)
                        return@launch
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ReceiptSaveFailure) {
                        captureFailed(true, R.string.capture_save_error)
                        return@launch
                    } catch (_: Exception) {
                        captureFailed(true, R.string.recognition_unavailable)
                        return@launch
                    }
                    when (result) {
                        AutomaticSave.Unreadable -> {
                            captureFailed(true, R.string.recognition_error)
                            return@launch
                        }
                        AutomaticSave.Duplicate -> {
                            debug?.record("DUPLICATE")
                            previousPreview = preview
                            indicate(CameraSignal.DUPLICATE)
                            return@launch
                        }
                        is AutomaticSave.Saved -> {
                            lastReceipt = result.signature
                            lastReadAngle = scan.readAngle
                        }
                    }
                    sessionCount++
                    previousPreview = preview
                    debug?.record("Photo saved")
                    timing?.finish(SystemClock.elapsedRealtime())?.let {
                        timings = it
                        debug?.record(it.toString())
                        android.util.Log.i("ReceiptTiming", it.toString())
                    }
                    indicate(CameraSignal.SUCCESS)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                captureFailed(automatic)
            } finally {
                pipeline?.cancel()
                temporary?.release()
                busy = null
            }
        }
    }

    @StringRes
    private fun appendSection(frames: List<ByteBuffer>): Int? {
        val scan = bestShot(frames) { automaticScan(decodeSection(it, 1800), checkFrame = false) }
        if (scan.quality != Quality.CLEAR || scan.image.width >= scan.image.height) {
            scan.image.recycle()
            return if (scan.quality != Quality.CLEAR) scan.quality.advice.second else R.string.portrait_required
        }
        return if (longReceipt.append(scan.image)) null else R.string.join_failed
    }

    fun rotate(scan: Scan) = process(text(R.string.rotating), text(R.string.rotate_error)) {
        Screen.Review(scan.rotated())
    }

    fun open(receipt: Receipt) {
        if (busy != null) return
        val group = series.firstOrNull { it.items.any { item -> item.receipt.uri == receipt.uri } }
        val pages = group?.items?.map { it.receipt } ?: listOf(receipt)
        screen = Screen.Document(pages, pages.indexOfFirst { it.uri == receipt.uri }, screen)
    }

    fun expand(scan: Scan) { screen = Screen.Photo(scan) }

    suspend fun preview(receipt: Receipt): Bitmap =
        withContext(archive) { store.preview(receipt) }

    // Apply the suggestion once, before the editor opens. Save always honors
    // the final image the user sees, including any subsequent manual rotation.
    private fun cameraReview(scan: Scan): Scan {
        val review = scan.forReview()
        if (review.quality != Quality.CLEAR) return review
        return try {
            val angle = textDirection(review.image, fallback = 0)
            if (angle == 0) review else review.copy(image = review.image.turned(angle)).also {
                review.release()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            review
        } catch (_: OutOfMemoryError) {
            review
        }
    }

    private fun textDirection(image: Bitmap, fallback: Int): Int {
        val side = maxOf(image.width, image.height)
        val sample = if (side <= 1280) image else image.scale(
            (1280 * image.width / side).coerceAtLeast(1), (1280 * image.height / side).coerceAtLeast(1))
        return try {
            if (minOf(sample.width, sample.height) < 32) return fallback
            val result = Tasks.await(recognizer.value.process(InputImage.fromBitmap(sample, 0)))
            val lines = result.textBlocks.flatMap { it.lines }
            if (lines.size < 2 && fallback == 0) return 0
            readingRotation(lines.map { it.angle }, fallback)
        } finally {
            if (sample !== image) sample.recycle()
        }
    }

    // Existing wide documents are adjusted for display only.
    suspend fun viewingAngle(image: Bitmap): Int {
        if (image.width <= image.height) return 0
        return withContext(Dispatchers.IO) { textDirection(image, fallback = 90) }
    }

    fun rename(series: ReceiptSeries, item: SeriesItem?, title: String) =
        update(text(R.string.renaming), text(R.string.rename_error)) {
            withContext(archive) { seriesStore.rename(series, item, title.trim()) }
            refresh()
            refreshJob?.join()
        }

    fun delete(series: ReceiptSeries, item: SeriesItem) =
        update(text(R.string.deleting), text(R.string.delete_error)) {
            withContext(archive) { seriesStore.delete(series, item) }
            refresh()
            refreshJob?.join()
        }

    fun save(scan: Scan) {
        if (scan.quality != Quality.CLEAR || screen !is Screen.Review) return
        val active = activeSeries
        val replace = replacing
        update(text(R.string.saving_photo), text(R.string.save_error)) {
            if (active == null) {
                withContext(archive) { store.save(scan.image) }
                screen = Screen.Home
                message = text(R.string.photo_saved)
                refresh()
                return@update
            }
            // A manual shutter press in auto mode can leave the same paper in view.
            val signature = if (autoPhoto && mode == CaptureMode.NORMAL) try {
                recognize(scan.image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } else null
            val cleaned = withContext(archive) { seriesStore.save(scan.image, active, replace) }
            if (replace != null) {
                finishCamera()
                message = if (cleaned) text(R.string.replaced) else text(R.string.replacement_warning)
                refreshJob?.join()
            } else if (mode != CaptureMode.NORMAL) {
                sessionCount++
                finishCamera()
                message = text(R.string.photo_saved)
            } else {
                sessionCount++
                screen = Screen.Camera
                if (autoPhoto && mode == CaptureMode.NORMAL) {
                    previousPreview = null
                    lastReceipt = signature
                    indicate(CameraSignal.SUCCESS)
                } else {
                    indicate(CameraSignal.MANUAL_SAVE)
                }
            }
        }
    }

    private fun process(status: String, error: String, work: () -> Screen) =
        update(status, error) { screen = withContext(Dispatchers.IO) { work() } }

    private fun update(status: String, error: String, work: suspend () -> Unit) {
        if (busy != null) return
        busy = status
        message = null
        viewModelScope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = error
            } finally {
                busy = null
            }
        }
    }
}
