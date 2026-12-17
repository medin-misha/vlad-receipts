package dev.vlad.receipts

/** One automatic attempt. Only elapsed durations and flags are retained, never image or OCR data. */
internal data class CaptureTimings(
    val finding: Long, val focusing: Long, val exposure: Long, val request: Long,
    val firstFrame: Long?, val burst: Long, val selection: Long, val reading: Long,
    val saving: Long, val total: Long, val attempts: Int, val reused: Boolean, val fixedLight: Boolean,
    val photos: Int, val refocusing: Long? = null
)

internal class CaptureClock {
    private var start = -1L
    private var focus = -1L
    private var settled = -1L
    private var trigger = -1L
    private var first = -1L
    private var burstEnd = -1L
    private var read = -1L
    private var save = -1L
    private var attempts = 0
    private var photos = 0
    private var refocusing: Long? = null
    private var reused = false
    private var fixed = false

    /** Called on the single analyzer thread, before handoff to the main thread. */
    fun preview(now: Long, state: AutoShutter.State, visible: Boolean, newRequest: Boolean) {
        if (state == AutoShutter.State.WAITING || state == AutoShutter.State.REMOVED ||
            (!visible && state == AutoShutter.State.SEARCHING)) {
            start = -1L
            focus = -1L
            attempts = 0
            settled = -1L
            return
        }
        if (start < 0 && visible) start = now
        if (newRequest) {
            if (focus < 0) focus = now
            attempts++
            settled = -1L
        }
        if (settled < 0 && (state == AutoShutter.State.EXPOSURE || state == AutoShutter.State.CAPTURE))
            settled = now
    }

    fun requested(now: Long, heldFocus: Boolean, heldLight: Boolean) {
        trigger = now
        reused = heldFocus
        fixed = heldLight
    }

    fun started(now: Long) { if (first < 0) first = now }
    fun received(now: Long, hasPhoto: Boolean) {
        burstEnd = now
        if (hasPhoto) photos++
    }
    fun refocused(start: Long, end: Long) {
        refocusing = (refocusing ?: 0L) + (end - start)
        // If AF times out, there is no second JPEG callback to close this interval.
        burstEnd = end
    }
    fun reading(now: Long) { read = now }
    fun saving(now: Long) { save = now }

    fun finish(now: Long): CaptureTimings {
        val begin = if (start in 0..trigger) start else trigger
        val af = focus.coerceIn(begin, trigger)
        val ready = settled.coerceIn(af, trigger)
        return CaptureTimings(af - begin, ready - af, trigger - ready, trigger - begin,
            first.takeIf { it >= trigger }?.minus(begin), burstEnd - trigger, read - burstEnd,
            save - read, now - save, now - begin, attempts, reused, fixed, photos, refocusing)
    }
}
