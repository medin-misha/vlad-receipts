package dev.vlad.receipts

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

internal fun enhanceInk(gray: Mat, output: Mat) {
    require(!gray.empty() && gray.type() == CvType.CV_8UC1)
    val clahe = Imgproc.createCLAHE(2.0)
    try {
        clahe.apply(gray, output)
    } finally {
        clahe.collectGarbage()
    }
}
