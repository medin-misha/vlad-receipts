package dev.vlad.receipts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDateTime

/** Owned by the model so menus, rotation and analyzer restarts keep the same session. */
internal class CameraDebugSessions(private val now: () -> Long) {
    private var nextId = 1
    private var previous = emptyList<CameraDebugLog>()
    var current by mutableStateOf<CameraDebugLog?>(null)
        private set

    val recent get() = (listOfNotNull(current) + previous).filter { it.hasEvents }.take(5)

    fun enable(enabled: Boolean) {
        if (enabled == (current != null)) return
        if (enabled) {
            current = CameraDebugLog(nextId++, now)
        } else {
            previous = recent
            current?.finish()
            current = null
        }
    }
}

/** Only diagnostic metadata. OCR runs on a worker, so writes and snapshots share a lock. */
internal class CameraDebugLog(val id: Int, private val now: () -> Long) {
    val started: LocalDateTime = LocalDateTime.now().withNano(0)
    private val startMs = now()
    private val lines = ArrayDeque<String>()
    private var length = 0
    private var omitted = 0
    private var lastState = ""
    private var lastSample = startMs
    private var finished = false

    val hasEvents @Synchronized get() = lines.isNotEmpty()

    @Synchronized
    fun sample(frame: CameraDiagnostics) {
        val state = with(frame) {
            "${history.last()} detection=$detection wait=$wait pass=$pass steps=$focusSteps " +
                "lastReset=$lastReset lensBusy=$lensBusy"
        }
        val time = now()
        if (state == lastState && time - lastSample < 2_000) return
        lastState = state
        lastSample = time
        with(frame) {
            record("$state light=$light stageMs=$elapsedMs af=${lens.af} ae=${lens.ae} " +
                "awb=${lens.awb} moving=${lens.moving} verified=$verified rotation=${viewport.rotation}")
        }
    }

    @Synchronized
    fun record(event: String) {
        if (finished) return
        val line = "+${now() - startMs} ms  $event\n"
        lines.addLast(line)
        length += line.length
        // Keep clipboard transactions small even after hours of scanning.
        while (length > 64_000) {
            length -= lines.removeFirst().length
            omitted++
        }
    }

    @Synchronized
    fun finish() {
        record("Session ended")
        finished = true
    }

    @Synchronized
    fun export(): String = buildString {
        appendLine("Receipts · Auto capture · Session #$id · $started")
        if (omitted > 0) appendLine("[$omitted earlier events omitted]")
        lines.forEach { append(it) }
    }
}
