package dev.vlad.receipts

import androidx.annotation.MainThread
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPointFactory
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView

internal enum class FocusResult { SUCCESS, FAILED, UNSUPPORTED }

@MainThread
internal fun focusReceipt(
    camera: LifecycleCameraController,
    preview: PreviewView,
    target: FocusTarget,
    hold: Boolean = false,
    meterExposure: Boolean = true,
    meterSize: Float? = null,
    done: (FocusResult) -> Unit
) {
    val info = camera.cameraInfo ?: return done(FocusResult.FAILED)
    val control = camera.cameraControl ?: return done(FocusResult.FAILED)
    if (preview.width == 0 || preview.height == 0) return done(FocusResult.FAILED)

    val future = try {
        val point = preview.meteringPointFactory.createPoint(
            target.x * preview.width, target.y * preview.height, meterSize ?: MeteringPointFactory.getDefaultPointSize()
        )
        // CameraX can report support for AF + AE when only AE is available.
        val af = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).build()
        if (info.isFocusMeteringSupported(af)) {
            control.startFocusAndMetering(receiptFocusAction(point, hold, meterExposure))
        } else null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: RuntimeException) {
        return done(FocusResult.FAILED)
    } ?: return done(FocusResult.UNSUPPORTED)

    future.addListener({
        val result = try {
            if (future.get().isFocusSuccessful) FocusResult.SUCCESS else FocusResult.FAILED
        } catch (error: Exception) {
            if (error.cause is UnsupportedOperationException) FocusResult.UNSUPPORTED else FocusResult.FAILED
        }
        done(result)
    }, preview.context.mainExecutor)
}
