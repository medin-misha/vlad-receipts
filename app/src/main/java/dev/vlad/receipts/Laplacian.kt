package dev.vlad.receipts

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

internal fun laplacianVariance(gray: Mat): Double =
    SharpnessBuffers().use { it.laplacianVariance(gray) }

internal fun SharpnessBuffers.laplacianVariance(gray: Mat): Double {
    require(!gray.empty() && gray.type() == CvType.CV_8UC1)
    val border = Core.BORDER_DEFAULT or Core.BORDER_ISOLATED
    Imgproc.Laplacian(gray, laplacian, CvType.CV_16S, 1, 1.0, 0.0, border)
    Core.meanStdDev(laplacian, mean, stdDev)
    stdDev.get(0, 0, sigma)
    return sigma[0] * sigma[0]
}
