package dev.vlad.receipts

import org.opencv.android.OpenCVLoader

internal object OpenCvRuntime {
    val available: Boolean by lazy {
        try {
            OpenCVLoader.initLocal()
        } catch (_: LinkageError) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}
