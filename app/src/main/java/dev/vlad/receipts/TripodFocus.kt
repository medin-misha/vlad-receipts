package dev.vlad.receipts

import dev.vlad.receipts.ReceiptDetector.Paper
import kotlin.math.abs

/** Compare the paper plane, not the location of the densest block of text on each slip. */
internal class TripodFrame private constructor(
    private val width: Int,
    private val height: Int,
    private val box: Paper,
    private val light: Int,
    private val horizontal: Int,
    private val vertical: Int
) {
    fun matches(previous: TripodFrame, allowShift: Boolean = false): Boolean {
        if (width != previous.width || height != previous.height) return false
        val old = previous.box
        val dx = maxOf(2, old.width / 25)
        val dy = maxOf(2, old.height / 25)
        // A replacement may be slid slightly sideways. Only permit this with
        // positive lens evidence. Keep the same size, light and stroke tests.
        val offsetX = if (allowShift) old.width / 5 else dx
        val offsetY = if (allowShift) old.height / 5 else dy
        return abs(box.width - old.width) <= dx && abs(box.height - old.height) <= dy &&
            abs(box.left - old.left) <= offsetX && abs(box.right - old.right) <= offsetX &&
            abs(box.top - old.top) <= offsetY && abs(box.bottom - old.bottom) <= offsetY &&
            abs(light - previous.light) <= 8 &&
            horizontal * 5 >= previous.horizontal * 4 && vertical * 5 >= previous.vertical * 4
    }

    companion object {
        /** Read the current preview without retaining the shared camera buffer. */
        fun measure(gray: IntArray, w: Int, h: Int, box: Paper): TripodFrame? {
            // Exclude the full-frame OCR fallback, partial sections and very narrow contours.
            if (box.left < 2 || box.top < 2 || box.right > w - 2 || box.bottom > h - 2 ||
                minOf(box.width, box.height) < 32) return null
            val dx = box.width / 10
            val dy = box.height / 10
            val light = IntArray(256)
            val horizontal = IntArray(256)
            val vertical = IntArray(256)
            var count = 0
            var nx = 0
            var ny = 0
            // Sampling every other pixel can miss every horizontal stroke of
            // evenly spaced small print. Dense sampling is cheap on a small slip.
            val stride = if (box.compact && box.width * box.height <= 320 * 320) 1 else 2
            for (y in box.top + dy until box.bottom - dy step stride) {
                for (x in box.left + dx until box.right - dx step stride) {
                    val i = y * w + x
                    val value = gray[i]
                    light[value]++
                    count++
                    val gx = abs(value - gray[i + 1])
                    val gy = abs(value - gray[i + w])
                    if (gx >= 22) {
                        horizontal[gx]++
                        nx++
                    }
                    if (gy >= 22) {
                        vertical[gy]++
                        ny++
                    }
                }
            }
            // An empty sheet, ruling line or barcode cannot demonstrate sharpness on both axes.
            if (minOf(nx, ny) < maxOf(24, count / 500)) return null
            val gx = upperQuartile(horizontal, nx)
            val gy = upperQuartile(vertical, ny)
            if (minOf(gx, gy) < 42) return null
            return TripodFrame(w, h, box, upperQuartile(light, count), gx, gy)
        }

        private fun upperQuartile(histogram: IntArray, count: Int): Int {
            var rank = count / 4
            for (i in histogram.indices.reversed()) {
                rank -= histogram[i]
                if (rank < 0) return i
            }
            return 0
        }
    }
}

internal class TripodFocus {
    private var locked: TripodFrame? = null
    private var rotation = 0
    private var started = 0L
    private var distance: Float? = null
    private var confirmed = false

    /** Baseline from the sharp preview after physical AF, before firing the shutter. */
    fun remember(frame: TripodFrame?, rotation: Int, started: Long, distance: Float? = null) {
        locked = frame.takeIf { distance == null || (distance.isFinite() && distance >= 0f) }
        this.rotation = rotation
        this.started = started
        this.distance = distance
        confirmed = false
    }

    /** Keep the original reference so successive small losses of sharpness cannot accumulate. */
    fun confirm() {
        confirmed = locked != null
    }

    /** Camera2 values are nullable when the device cannot report them. */
    fun reuse(
        frame: TripodFrame?, rotation: Int, now: Long,
        focused: Boolean? = null, moving: Boolean? = null, distance: Float? = null
    ): Boolean {
        val old = locked ?: return false
        val baseline = this.distance
        // Lens position is an additional veto, never proof that the paper is in focus.
        val sameDistance = baseline != null && distance != null &&
            abs(distance - baseline) <= maxOf(.05f, .03f * baseline)
        val verified = focused == true || (moving == false && sameDistance)
        val distanceInvalid = distance != null &&
            (!distance.isFinite() || distance < 0f || (baseline != null && !sameDistance))
        // With no positive camera metadata, retain the previous conservative lifetime.
        val expired = now < started || (!verified && now - started > 9_000L)
        if (!confirmed || frame == null || this.rotation != rotation || expired ||
            moving == true || focused == false || distanceInvalid ||
            !frame.matches(old, allowShift = verified && sameDistance)) {
            reset()
            return false
        }
        // A subsequent attempt needs its own successful capture before another reuse.
        confirmed = false
        return true
    }

    fun reset() {
        locked = null
        distance = null
        confirmed = false
    }
}
