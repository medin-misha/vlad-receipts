package dev.vlad.receipts

import android.annotation.SuppressLint
import android.hardware.camera2.CaptureResult
import android.os.SystemClock
import androidx.camera.core.CameraInfo
import androidx.camera.core.impl.CameraCaptureCallback
import androidx.camera.core.impl.CameraCaptureResult
import androidx.camera.core.impl.CameraInfoInternal
import java.util.concurrent.Executor

/** Sensor timestamps are compared only with ImageInfo.timestamp, never with elapsedRealtime. */
internal data class LensReading(
    val timestamp: Long = 0,
    val receivedMs: Long = 0,
    val af: Int? = null,
    val moving: Boolean? = null,
    val distance: Float? = null,
    val ae: Int? = null,
    val awb: Int? = null
) {
    val locked get() = af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
    val exposureLocked get() = ae == CaptureResult.CONTROL_AE_STATE_LOCKED
    val failedLock get() = af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
    val scanning get() = af == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN ||
        af == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
    val focused: Boolean? get() = when (af) {
        CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> true
        null -> null
        else -> false
    }

    fun currentFor(imageTime: Long, now: Long) =
        timestamp > 0 && imageTime - timestamp in 0..140_000_000L && now - receivedMs in 0..180L

    companion object { val UNKNOWN = LensReading() }
}

// Some HALs report LENS_STATE_MOVING indefinitely after AF_STATE_FOCUSED_LOCKED.
// Require a series of independent locked results, constant optical distance and
// a sharp current preview before treating that contradictory flag as stale.
internal fun LensReading.hasStableDistance(history: ArrayDeque<LensReading>): Boolean {
    if (!locked || moving != true || distance == null || !distance.isFinite() || distance < 0f) return false
    var last = timestamp
    var count = 1
    for (i in history.indices.reversed()) {
        val earlier = history[i]
        if (earlier.timestamp >= last) continue
        if (!earlier.locked || earlier.moving != true || earlier.distance != distance ||
            last - earlier.timestamp > 100_000_000L) break
        last = earlier.timestamp
        count++
        if (count >= 4 && timestamp - last >= 140_000_000L) return true
    }
    return false
}

// LifecycleCameraController builds its own use cases in CameraX 1.4.2. Isolate the
// optional read-only session observer here. Missing metadata keeps the normal AF path.
@SuppressLint("RestrictedApi")
internal class LensMonitor {
    private val recent = ArrayDeque<LensReading>(20)

    @Synchronized
    private fun record(value: LensReading) {
        if (recent.size == 20) recent.removeFirst()
        recent.addLast(value)
    }

    fun sample(imageTime: Long, now: Long, sharp: () -> Boolean): LensReading {
        val reading = synchronized(this) {
            val current = recent.lastOrNull { it.currentFor(imageTime, now) } ?: return LensReading.UNKNOWN
            if (!current.hasStableDistance(recent)) return current
            current
        }
        // Never hold the callback lock during pixel analysis.
        return if (sharp()) reading.copy(moving = false) else reading
    }

    fun attach(info: CameraInfo?, executor: Executor): () -> Unit {
        val camera = info as? CameraInfoInternal ?: return {}
        val callback = object : CameraCaptureCallback() {
            @Volatile var active = true
            override fun onCaptureCompleted(captureConfigId: Int, result: CameraCaptureResult) {
                if (!active) return
                try {
                    val r = result.captureResult ?: return
                    val timestamp = r[CaptureResult.SENSOR_TIMESTAMP] ?: return
                    record(LensReading(timestamp, SystemClock.elapsedRealtime(),
                        r[CaptureResult.CONTROL_AF_STATE],
                        r[CaptureResult.LENS_STATE]?.let { it == CaptureResult.LENS_STATE_MOVING },
                        r[CaptureResult.LENS_FOCUS_DISTANCE], r[CaptureResult.CONTROL_AE_STATE],
                        r[CaptureResult.CONTROL_AWB_STATE]))
                } catch (_: RuntimeException) {
                    // A vendor can omit optional metadata. Never interrupt capture.
                }
            }
        }
        try {
            camera.addSessionCaptureCallback(executor, callback)
        } catch (_: RuntimeException) {
            return {}
        }
        return {
            callback.active = false
            runCatching { camera.removeSessionCaptureCallback(callback) }
            synchronized(this) { recent.clear() }
        }
    }
}
