package dev.vlad.receipts

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import androidx.annotation.MainThread
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.view.LifecycleCameraController
import java.util.concurrent.Executor

/** One instance for the lifetime of an active automatic camera and its current torch setting. */
internal class FixedLight(private val driver: Driver, private val main: Executor) : AutoCloseable {
    constructor(camera: LifecycleCameraController, main: Executor) : this(CameraLight(camera, main), main)

    internal interface Driver {
        /** False means the device does not offer an exposure lock. */
        @MainThread fun freeze(color: Boolean, done: (Boolean) -> Unit): Boolean
        @MainThread fun restore()
    }

    private class Request(val level: Int, val started: Long, val reportsAe: Boolean) {
        var applied = false
    }

    private var request: Request? = null
    private var closed = false
    private var disabled = false
    private var retrying = false
    private var refresh = false
    @Volatile var locked = false
        private set

    /** Called on the analysis worker. Both the motion and brightness gates still apply. */
    @Synchronized
    fun ready(
        exposure: ExposureWindow, lightStable: Boolean, now: Long, aeState: Int? = null,
        awbState: Int? = null
    ): Boolean {
        if (closed) return false
        if (refresh) {
            refresh = false
            exposure.reset()
            return false
        }
        if (disabled) return true
        val current = request
        if (current == null) {
            if (!lightStable || !exposure.lockable ||
                (aeState != null && aeState != CaptureResult.CONTROL_AE_STATE_CONVERGED)) return true
            val color = awbState == null || awbState == CaptureResult.CONTROL_AWB_STATE_CONVERGED
            val next = Request(exposure.level, now, aeState != null)
            request = next
            main.execute { freeze(next, color) }
            return false
        }

        if (!exposure.matches(current.level)) {
            recover()
            return false
        }
        // A successful submission can arrive just before the first locked camera frame.
        val confirmed = aeState == CaptureResult.CONTROL_AE_STATE_LOCKED ||
            (aeState == null && (locked || !current.reportsAe))
        if (current.applied && confirmed) {
            locked = true
            if (lightStable) retrying = false
            return true
        }
        if (locked || now - current.started >= 400L) {
            // Some devices advertise the lock but reject or silently ignore it.
            disabled = true
            recover()
        }
        return false
    }

    @MainThread
    @Synchronized
    private fun freeze(next: Request, color: Boolean) {
        if (request !== next) return
        if (!driver.freeze(color) { applied(next, it) }) {
            request = null
            disabled = true
        }
    }

    @MainThread
    @Synchronized
    private fun applied(next: Request, success: Boolean) {
        if (request !== next) return
        if (success) next.applied = true
        else {
            disabled = true
            refresh = true
            reset()
        }
    }

    /** Changed paper stock, clipped highlights or a persistently unreadable visible sheet. */
    @Synchronized
    fun recover() {
        if (request == null) return
        request = null
        locked = false
        refresh = true
        if (retrying) disabled = true
        retrying = true
        main.execute { driver.restore() }
    }

    @MainThread
    @Synchronized
    fun reset() {
        request = null
        locked = false
        retrying = false
        driver.restore()
    }

    @MainThread
    @Synchronized
    override fun close() {
        closed = true
        reset()
    }
}

/** Preserve CameraX's torch and metering controls. Override only the supported lock keys. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private class CameraLight(
    private val camera: LifecycleCameraController,
    private val main: Executor
) : FixedLight.Driver {
    private var restoreOptions: (() -> Unit)? = null

    override fun freeze(color: Boolean, done: (Boolean) -> Unit): Boolean {
        try {
            val info = Camera2CameraInfo.from(camera.cameraInfo ?: return false)
            if (info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) != true) {
                return false
            }
            val control = Camera2CameraControl.from(camera.cameraControl ?: return false)
            val options = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            if (color && info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) {
                options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            }
            val previous = control.captureRequestOptions
            restoreOptions = { control.setCaptureRequestOptions(previous) }
            val future = control.addCaptureRequestOptions(options.build())
            future.addListener({ done(runCatching { future.get() }.isSuccess) }, main)
        } catch (_: RuntimeException) {
            done(false)
        }
        return true
    }

    override fun restore() {
        val previous = restoreOptions ?: return
        restoreOptions = null
        runCatching { previous() } // The lifecycle may already have released this camera.
    }
}
