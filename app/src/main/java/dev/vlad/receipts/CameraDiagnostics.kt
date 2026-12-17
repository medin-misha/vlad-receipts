package dev.vlad.receipts

import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.ReceiptDetector.Paper

internal enum class Detection { NONE, PAPER, PRINT, CLIPPED, FULL_FRAME }

internal enum class FocusReset { EDGE, PRINT_LOST, OUTLINE, MOTION, TIMEOUT, GAP, RETRY }

/** No pixels, OCR output, or mutable camera objects cross the thread boundary. */
internal data class CameraDiagnostics(
    val viewport: PreviewViewport,
    val box: Paper?,
    val detection: Detection,
    val target: FocusTarget?,
    val pass: FocusPass?,
    val lens: LensReading,
    val verified: Boolean?,
    val focusSteps: Int,
    val light: Int,
    val wait: AutoShutter.Wait?,
    val lastReset: FocusReset?,
    val history: List<State>,
    val elapsedMs: Long
) {
    val lensBusy get() = lens.moving == true || lens.scanning
}

/** One trace per analysis run, only when the user has enabled the overlay. */
internal class CameraTrace {
    private var history = emptyList<State>()
    private var since = 0L
    private var steps = 0
    private var last = -1L
    private var lastFrame = -1L
    private var activeFocus = false
    private var reset: FocusReset? = null
    private var previousDetection: Detection? = null

    fun sample(
        now: Long, viewport: PreviewViewport, seen: ReceiptDetector.Observation, clipped: Paper?,
        state: State, shutter: AutoShutter, lens: LensReading, newFocus: Boolean
    ): CameraDiagnostics? {
        val box = if (seen.clipped) clipped else seen.focusArea ?: seen.box
        val detection = when {
            seen.clipped -> Detection.CLIPPED
            box == null -> Detection.NONE
            box.width == viewport.width && box.height == viewport.height -> Detection.FULL_FRAME
            seen.printed -> Detection.PRINT
            else -> Detection.PAPER
        }
        val request = shutter.focus
        if (newFocus && activeFocus && state != State.WAITING && state != State.REMOVED) {
            reset = when {
                now - lastFrame > 400 -> FocusReset.GAP
                seen.clipped -> FocusReset.EDGE
                !seen.printed -> FocusReset.PRINT_LOST
                shutter.waitingFor == AutoShutter.Wait.TIMEOUT -> FocusReset.TIMEOUT
                shutter.waitingFor == AutoShutter.Wait.OUTLINE -> FocusReset.OUTLINE
                request != null -> FocusReset.RETRY
                else -> FocusReset.MOTION
            }
        }
        lastFrame = now
        activeFocus = request != null && request.pass != FocusPass.SEARCH
        if (newFocus && request != null) steps++
        val changed = history.lastOrNull() != state
        if (changed) {
            since = now
            history = (history + state).takeLast(4)
        }
        if (!changed && !newFocus && detection == previousDetection && now - last < 100) return null
        last = now
        previousDetection = detection
        return CameraDiagnostics(viewport, box.takeUnless { detection == Detection.FULL_FRAME },
            detection, request?.takeUnless { it.pass == FocusPass.CONTINUOUS || it.reused }?.target,
            request?.pass, lens, request?.metadataConfirmed, steps, shutter.lightLevel,
            shutter.waitingFor, reset, history, now - since)
    }
}
