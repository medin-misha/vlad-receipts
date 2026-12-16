package dev.vlad.receipts

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

internal fun thresholdInk(gray: Mat, output: Mat) {
    require(!gray.empty() && gray.type() == CvType.CV_8UC1)
    // Sample paper around each stroke while following gradual changes in lighting.
    val radius = maxOf(7, maxOf(gray.rows(), gray.cols()) / 100)
    Imgproc.adaptiveThreshold(
        gray, output, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
        Imgproc.THRESH_BINARY, 2 * radius + 1, 7.0
    )
}
