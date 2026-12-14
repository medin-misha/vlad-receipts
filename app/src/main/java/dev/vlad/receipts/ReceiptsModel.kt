package dev.vlad.receipts

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import androidx.core.graphics.scale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object SeriesList : Screen
    data class SeriesDetail(val id: String) : Screen
    data object Camera : Screen
    data class Review(val scan: Scan) : Screen
    data class Crop(val scan: Scan) : Screen
    data class Document(val pages: List<Receipt>, val startIndex: Int, val origin: Screen) : Screen
    data class Photo(val scan: Scan) : Screen
}

enum class CameraSignal { SUCCESS, FAILURE, DUPLICATE, MANUAL_SAVE }

class ReceiptsModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val store = ReceiptStore(resolver)
    private val seriesStore = SeriesStore(application, store)
    private val archive = Dispatchers.IO.limitedParallelism(1)
    private var activeSeries: ReceiptSeries? = null
    private var cameraOrigin: Screen = Screen.Home
    var replacing by mutableStateOf<SeriesItem?>(null)
        private set
    var series by mutableStateOf<List<ReceiptSeries>>(emptyList())
        private set
    private val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var refreshJob: Job? = null
    private val preferences = application.getSharedPreferences("camera", Application.MODE_PRIVATE)
    private val audio = application.getSystemService(AudioManager::class.java)
    private var shutterSound: SoundPool? = null
    private var clickId = 0
    private var signalJob: Job? = null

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
    val batchStep: BatchStep
        get() = when {
            showingConfirmation -> BatchStep.CONFIRMING
            sessionCount == 0 -> BatchStep.FIRST
            else -> BatchStep.NEXT
        }

    var receipts by mutableStateOf<List<Receipt>?>(null)
        private set
    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                val (files, groups) = withContext(archive) {
                    val files = store.list()
                    files to seriesStore.list(files)
                }
                receipts = files
                series = groups
                activeSeries?.let { active ->
                    sessionCount = groups.find { it.id == active.id }?.items?.size ?: 0
                }
                val detail = screen as? Screen.SeriesDetail
                if (detail != null && groups.none { it.id == detail.id }) screen = Screen.SeriesList
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (receipts == null) receipts = emptyList()
                val detail = screen as? Screen.SeriesDetail
                if (detail != null && series.none { it.id == detail.id }) screen = Screen.SeriesList
                message = "Не удалось открыть список чеков"
            }
        }
    }

    private fun resetFeedback() {
        signalJob?.cancel()
        signal = null
        showingConfirmation = false
        receiptRemoved()
    }

    fun showSeries() { screen = Screen.SeriesList }

    fun showSeries(series: ReceiptSeries) { screen = Screen.SeriesDetail(series.id) }

    fun camera() = resumeSeries(ReceiptSeries.start(preferences.getBoolean("autoPhoto", false)))

    fun resumeSeries(series: ReceiptSeries, replace: SeriesItem? = null) {
        if (busy != null) return
        message = null
        resetFeedback()
        cameraOrigin = screen
        activeSeries = series
        replacing = replace
        sessionCount = series.items.size
        autoPhoto = replace == null && series.auto
        screen = Screen.Camera
        if (autoPhoto) prepareSound()
    }

    private fun finishCamera() {
        val active = checkNotNull(activeSeries)
        message = null
        screen = if (sessionCount > 0) Screen.SeriesDetail(active.id) else cameraOrigin
        resetFeedback()
        activeSeries = null
        replacing = null
        sessionCount = 0
        refresh()
    }

    fun changeAutoPhoto(enabled: Boolean) {
        val active = activeSeries ?: return
        if (replacing != null) return
        autoPhoto = enabled
        activeSeries = active.copy(auto = enabled)
        resetFeedback()
        preferences.edit().putBoolean("autoPhoto", enabled).apply()
        if (enabled) prepareSound()
        if (sessionCount > 0) viewModelScope.launch {
            try {
                withContext(archive) { seriesStore.mode(active.id, enabled) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Не удалось запомнить режим серии"
            }
        }
    }

    fun receiptRemoved() {
        previousPreview = null
        lastReceipt = null
        if (signal == CameraSignal.DUPLICATE) {
            signalJob?.cancel()
            signal = null
        }
    }

    private fun prepareSound() {
        if (shutterSound != null) return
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
        showingConfirmation = result == CameraSignal.SUCCESS
        if (showingConfirmation) runCatching {
            // SoundPool applies this gain on top of the user's media volume.
            if (audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL && clickId != 0) {
                shutterSound?.play(clickId, 0.25f, 0.25f, 1, 0, 1f)
            }
        }
        signalJob = viewModelScope.launch {
            // The edge glow is shorter than the confirmation and shutter lock.
            if (result == CameraSignal.SUCCESS) launch {
                delay(3_000L)
                showingConfirmation = false
            }
            delay(if (result == CameraSignal.SUCCESS) 1100L else 1800L)
            signal = null
        }
    }

    fun captureFailed(automatic: Boolean, reason: String = "Не удалось сделать снимок. Попробуйте ещё раз.") {
        if (screen != Screen.Camera) return
        if (automatic) indicate(CameraSignal.FAILURE)
        message = reason
    }

    override fun onCleared() {
        if (recognizer.isInitialized()) recognizer.value.close()
        shutterSound?.release()
        super.onCleared()
    }
    fun notifyUser(text: String?) { message = text }

    fun back() {
        if (busy != null) return
        when (val current = screen) {
            Screen.Camera -> finishCamera()
            is Screen.Crop -> screen = Screen.Review(current.scan)
            is Screen.Photo -> screen = Screen.Review(current.scan)
            is Screen.Review -> screen = if (activeSeries != null) Screen.Camera else Screen.Home
            is Screen.Document -> screen = current.origin
            is Screen.SeriesDetail -> showSeries()
            else -> screen = Screen.Home
        }
    }

    fun photo(uri: Uri) = process("Проверяем снимок…", "Не удалось прочитать фото. Выберите другое.") {
        Screen.Review(Scan.decode(ImageDecoder.createSource(resolver, uri), fromCamera = false))
    }

    private suspend fun recognize(image: Bitmap): ReceiptText.Signature? {
        val client = recognizer.value
        return withContext(Dispatchers.IO) {
            // Text stays in memory. Only the image is written to the PDF.
            val rotations = if (image.width > image.height) listOf(0, 90, 270) else listOf(0)
            rotations.firstNotNullOfOrNull { rotation ->
                val result = Tasks.await(client.process(InputImage.fromBitmap(image, rotation)))
                ReceiptText.signature(result.textBlocks.flatMap { block -> block.lines.map { it.text } })
            }
        }
    }

    fun capture(bytes: ByteArrayOutputStream, preview: PreviewSample?) {
        if (screen != Screen.Camera || busy != null) return
        val active = activeSeries ?: return
        val automatic = preview != null
        busy = "Проверяем снимок…"
        message = null
        viewModelScope.launch {
            try {
                val scan = withContext(Dispatchers.Default) {
                    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes.toByteArray()))
                    Scan.decode(source, fromCamera = true, automatic = automatic)
                }
                if (!automatic) {
                    screen = Screen.Review(scan)
                } else if (scan.quality != Quality.CLEAR) {
                    captureFailed(true, scan.quality.advice.second)
                } else {
                    busy = "Распознаём чек…"
                    val recognized = try {
                        recognize(scan.image)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        captureFailed(true, "Не удалось запустить распознавание. Снимите чек вручную.")
                        return@launch
                    }
                    if (recognized == null) {
                        captureFailed(true, "Не удалось распознать чек. Покажите цены и итог или снимите вручную.")
                        return@launch
                    }
                    if (lastReceipt?.sameAs(recognized) == true) {
                        previousPreview = preview
                        indicate(CameraSignal.DUPLICATE)
                        return@launch
                    }
                    busy = "Сохраняем PDF…"
                    try {
                        refreshJob?.cancel()
                        withContext(archive) { seriesStore.save(scan.image, active, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        captureFailed(true, "PDF не сохранён. Проверьте свободное место и повторите съёмку.")
                        return@launch
                    }
                    sessionCount++
                    previousPreview = preview
                    lastReceipt = recognized
                    indicate(CameraSignal.SUCCESS)
                    refresh()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                captureFailed(automatic)
            } finally {
                busy = null
            }
        }
    }

    fun rotate(scan: Scan) = process("Поворачиваем…", "Не удалось повернуть фото") {
        Screen.Review(scan.rotated())
    }

    fun edit(scan: Scan) { screen = Screen.Crop(scan) }

    fun crop(scan: Scan, bounds: Rect) = process("Проверяем снимок…", "Не удалось обрезать фото") {
        Screen.Review(scan.cropped(bounds))
    }

    fun open(receipt: Receipt) {
        if (busy != null) return
        val group = series.firstOrNull { it.items.any { item -> item.receipt.uri == receipt.uri } }
        val pages = group?.items?.map { it.receipt } ?: listOf(receipt)
        screen = Screen.Document(pages, pages.indexOfFirst { it.uri == receipt.uri }, screen)
    }

    fun expand(scan: Scan) { screen = Screen.Photo(scan) }

    suspend fun preview(receipt: Receipt): Bitmap =
        withContext(archive) { store.preview(receipt.uri) }

    // Old PDFs may contain a sideways camera frame. Only rotate the on-screen copy.
    suspend fun viewingAngle(image: Bitmap): Int {
        if (image.width <= image.height) return 0
        val client = recognizer.value
        return withContext(Dispatchers.IO) {
            val sample = if (image.width <= 1280) image else
                image.scale(1280, (1280 * image.height / image.width).coerceAtLeast(1))
            try {
                val result = Tasks.await(client.process(InputImage.fromBitmap(sample, 0)))
                readingRotation(result.textBlocks.flatMap { block -> block.lines.map { it.angle } })
            } finally {
                if (sample !== image) sample.recycle()
            }
        }
    }

    fun rename(series: ReceiptSeries, item: SeriesItem?, title: String) =
        update("Меняем название…", "Не удалось изменить название") {
            withContext(archive) { seriesStore.rename(series, item, title.trim()) }
            refresh()
            refreshJob?.join()
        }

    fun delete(series: ReceiptSeries, item: SeriesItem) =
        update("Удаляем чек…", "Не удалось удалить PDF") {
            withContext(archive) { seriesStore.delete(series, item) }
            refresh()
            refreshJob?.join()
        }

    fun save(scan: Scan) {
        if (scan.quality != Quality.CLEAR || screen !is Screen.Review) return
        val active = activeSeries
        val replace = replacing
        update("Сохраняем PDF…", "Не удалось сохранить PDF. Проверьте свободное место.") {
            if (active == null) {
                withContext(archive) { store.save(scan.image) }
                screen = Screen.Home
                message = "PDF сохранён в «Загрузки/Чеки»"
                refresh()
                return@update
            }
            // A manual shutter press in auto mode can leave the same paper in view.
            val signature = if (autoPhoto) try {
                recognize(scan.image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } else null
            refreshJob?.cancel()
            val cleaned = withContext(archive) { seriesStore.save(scan.image, active, replace) }
            if (replace != null) {
                finishCamera()
                message = if (cleaned) "Чек заменён" else "Чек заменён. Старый PDF остался в загрузках."
                refreshJob?.join()
            } else {
                sessionCount++
                screen = Screen.Camera
                if (autoPhoto) {
                    previousPreview = null
                    lastReceipt = signature
                    indicate(CameraSignal.SUCCESS)
                } else {
                    indicate(CameraSignal.MANUAL_SAVE)
                }
                refresh()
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
