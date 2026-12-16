package dev.vlad.receipts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Automatic mode gets a fresh light preference on entry. The manual setting survives it. */
internal class TorchSession(automatic: Boolean) {
    var wanted by mutableStateOf(automatic)

    fun needsChange(available: Boolean, actual: Boolean) = available && wanted != actual
}

/** CameraX can acknowledge a command before or after its observable state changes. */
internal class TorchCommand(val desired: Boolean) {
    var acknowledged = false
    fun finished(actual: Boolean) = acknowledged && actual == desired
}
