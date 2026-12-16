package dev.vlad.receipts

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** One local client per model, shared by warm-up, capture and document viewing. */
internal class ReceiptRecognizer(
    scope: CoroutineScope,
    factory: () -> TextRecognizer = { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
) {
    private val client = lazy(factory)
    val value get() = client.value

    init {
        // Clearing the model cancels its scope. Close only once active workers
        // have finished, even if cancellation arrived during client creation.
        scope.coroutineContext.job.invokeOnCompletion {
            if (client.isInitialized()) client.value.close()
        }
    }

    private val warmup = lazy {
        scope.launch(Dispatchers.IO) {
            if (client.isInitialized()) return@launch
            try {
                val reader = client.value
                ensureActive()
                // A tiny neutral NV21 frame loads the bundled model without
                // reading the camera, retaining a Bitmap or blocking a worker.
                val image = InputImage.fromByteArray(ByteArray(64 * 64 * 3 / 2) { 128.toByte() },
                    64, 64, 0, InputImage.IMAGE_FORMAT_NV21)
                suspendCoroutine { done ->
                    reader.process(image).addOnCompleteListener { done.resume(Unit) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed lazy initialization remains retryable on the first real photo.
            }
        }
    }

    fun warmUp(): Job = warmup.value
}
