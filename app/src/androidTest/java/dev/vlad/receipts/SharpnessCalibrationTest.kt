package dev.vlad.receipts

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.core.graphics.createBitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class SharpnessCalibrationTest {
    private data class Blur(val x: Int = 1, val y: Int = 1, val sigma: Double = 0.0)

    @Test fun horizontalMotionReducesScore() = compare(Blur(x = 5), Blur(x = 11))

    @Test fun verticalMotionReducesScore() = compare(Blur(y = 5), Blur(y = 11))

    @Test fun defocusReducesScore() = compare(Blur(sigma = 1.3), Blur(sigma = 2.6))

    private fun compare(mild: Blur, strong: Blur) {
        assertTrue("OpenCV failed to load", OpenCvRuntime.available)
        val original = Mat()
        val filtered = Mat()
        try {
            drawReceipt(original)
            fun measure(blur: Blur): ZoneQuality {
                val gray = when {
                    blur.sigma > 0 -> {
                        Imgproc.GaussianBlur(original, filtered, Size(0.0, 0.0), blur.sigma)
                        filtered
                    }
                    blur.x > 1 || blur.y > 1 -> {
                        Imgproc.blur(original, filtered, Size(blur.x.toDouble(), blur.y.toDouble()))
                        filtered
                    }
                    else -> original
                }
                val quality = zoneQuality(gray)
                val edges = directionalEdges(gray)
                Log.i("SharpnessCalibration",
                    "kernelX=${blur.x} kernelY=${blur.y} sigma=${blur.sigma} " +
                        "p99X=${edges.x} p99Y=${edges.y} energy=${edges.energy} " +
                        "laplacianVariance=${laplacianVariance(gray)} " +
                        "score=${quality.score} blurry=${if (quality.blurry) 1 else 0}")
                return quality
            }

            val clear = measure(Blur())
            val medium = measure(mild)
            val soft = measure(strong)
            assertFalse(clear.blurry)
            assertTrue("Strong blur should block capture", soft.blurry)
            // A zero score means no text zones survived, so it cannot establish a ranking.
            assertTrue("No text zones for $strong", soft.score > 0.0)
            assertTrue("Scores: ${clear.score}, ${medium.score}, ${soft.score}",
                clear.score > medium.score && medium.score > soft.score)
        } finally {
            filtered.release()
            original.release()
        }
    }

    private fun drawReceipt(gray: Mat) {
        val bitmap = createBitmap(720, 1440)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(235, 235, 235))
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(32, 32, 32)
                typeface = Typeface.MONOSPACE
                textSize = 32f
            }
            val items = listOf("OAT MILK 1L" to "2.49", "RED APPLES 1KG" to "3.25",
                "WHEAT BREAD" to "1.85", "GREEN TEA 100G" to "4.20")
            repeat(24) { row ->
                val (name, price) = items[row % items.size]
                val baseline = 110f + 53f * row
                ink.textAlign = Paint.Align.LEFT
                canvas.drawText(name, 56f, baseline, ink)
                ink.textAlign = Paint.Align.RIGHT
                canvas.drawText(price, 664f, baseline, ink)
            }
            Utils.bitmapToMat(bitmap, gray)
            Imgproc.cvtColor(gray, gray, Imgproc.COLOR_RGBA2GRAY)
        } finally {
            bitmap.recycle()
        }
    }
}
