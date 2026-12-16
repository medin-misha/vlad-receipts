package dev.vlad.receipts

import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPoint
import java.util.concurrent.TimeUnit

/** Only normal auto capture owns a focus lock across multiple sheets. */
internal fun receiptFocusAction(
    point: MeteringPoint, hold: Boolean = false, meterExposure: Boolean = true
): FocusMeteringAction {
    val flags = if (meterExposure) FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        else FocusMeteringAction.FLAG_AF
    val action = FocusMeteringAction.Builder(point, flags)
    if (hold) action.disableAutoCancel() else action.setAutoCancelDuration(15, TimeUnit.SECONDS)
    return action.build()
}
