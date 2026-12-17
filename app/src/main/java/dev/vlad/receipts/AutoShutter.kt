package dev.vlad.receipts

internal enum class FocusPass { SEARCH, TEXT, RETRY, CONTINUOUS }

/** Search can wake a defocused lens but cannot authorize a photo. */
internal class FocusRequest(
    val target: FocusTarget, val started: Long, val pass: FocusPass,
    val frame: TripodFrame? = null, val initial: LensReading = LensReading.UNKNOWN,
    val sweep: FocusSweep? = null
) {
    @Volatile var result: FocusResult? = null
    @Volatile var reused = false
    @Volatile var dispatched: Long? = null
    var measured: TripodFrame? = null
    var metadataConfirmed = false
        private set
    private var sawScan = false
    private var lastLocked = 0L
    private var sharp: TripodFrame? = null

    /** Only fresh sensor results after this AF cycle can replace a missing callback. */
    fun observe(lens: LensReading, now: Long, measure: () -> TripodFrame?) {
        val sent = dispatched ?: return
        if (lens.timestamp <= initial.timestamp || lens.receivedMs <= sent) return
        if (lens.scanning) sawScan = true
        if (!lens.locked || lens.moving == true || now - sent < 160 ||
            (!sawScan && (initial.locked || initial.af == null))) {
            sharp = null
            return
        }
        if (lens.timestamp <= lastLocked) return
        val current = measure()
        val previous = sharp
        if (current != null && previous != null && current.matches(previous) &&
            lens.timestamp - lastLocked <= 200_000_000L) metadataConfirmed = true
        lastLocked = lens.timestamp
        sharp = current
    }
}

internal class AutoShutter(
    private val previous: PreviewSample? = null,
    private val avoid: FocusTarget? = null,
    private val fixedLight: FixedLight? = null
) {
    enum class State { SEARCHING, REPOSITION, STEADY, FOCUSING, EXPOSURE, CAPTURE, WAITING, REMOVED }

    enum class Wait { MOTION, OUTLINE, TIMEOUT, LIGHT, LIGHT_LOCK, SETTLING }
    var waitingFor: Wait? = null
        private set
    val lightLevel get() = exposure.level

    private val motion = ReceiptMotion()
    private val stability = StabilityWindow()
    private val exposure = ExposureWindow()
    private var searchingSince = -1L
    private var clippedSince = -1L
    private var trackingSince = -1L
    private var previousTime = -1L
    private var emptySince = -1L
    private var breathingSince = -1L
    var captured: PreviewSample? = null
        private set
    var focus: FocusRequest? = null
        private set

    private fun reset() {
        motion.reset()
        stability.reset()
        exposure.reset()
        focus = null
        searchingSince = -1L
        clippedSince = -1L
        trackingSince = -1L
        breathingSince = -1L
    }

    fun reorient() {
        reset()
        emptySince = -1L
    }

    private fun search(
        gray: IntArray, w: Int, h: Int, box: ReceiptDetector.Paper?, now: Long, waiting: State
    ): State {
        if (searchingSince < 0) searchingSince = now
        val last = focus?.takeIf { it.pass == FocusPass.SEARCH }
        if (now - searchingSince < 450) return waiting
        if (last == null || now - last.started >= 2_000) {
            val point = if (box == null) FocusTarget(.5f, .5f)
                else FocusTarget.locate(gray, w, h, box, last?.target)
            focus = FocusRequest(point, now, FocusPass.SEARCH)
        }
        return State.FOCUSING
    }

    private fun keepPending(now: Long): Boolean {
        val request = focus ?: return false
        if (!motion.focusBreathing || request.reused || request.result != null ||
            request.metadataConfirmed || (request.pass != FocusPass.TEXT && request.pass != FocusPass.RETRY)) return false
        if (breathingSince < 0) breathingSince = now
        return now - breathingSince <= 260 && now - request.started <= 1_200
    }

    fun update(
        gray: IntArray, w: Int, h: Int, seen: ReceiptDetector.Observation, now: Long,
        lens: LensReading = LensReading.UNKNOWN, rotation: Int = 0
    ): State {
        waitingFor = null
        if (captured != null) return State.WAITING
        val continuous = previousTime >= 0 && now - previousTime in 1..400
        previousTime = now
        if (!continuous) reset()
        val box = seen.box
        // Time spent looking for focus is not evidence that the paper is cut.
        if (!seen.clipped || box != null) clippedSince = -1L
        else if (clippedSince < 0) clippedSince = now
        if (previous != null) {
            if (seen.visible || seen.printed || !continuous) emptySince = -1L
            if (!seen.visible && !seen.printed && emptySince < 0) emptySince = now
            if (emptySince >= 0 && now - emptySince >= 140) return State.REMOVED
            // A changed sheet enters the ordinary motion window immediately, even
            // while the success banner is visible. The OCR signature stays live.
            if (seen.printed && !seen.clipped && box != null && previous.unchanged(gray, w, box)) {
                reset()
                return State.WAITING
            }
        }

        if (box == null || !seen.printed || seen.clipped) {
            trackingSince = -1L
            stability.reset()
            exposure.reset()
            if (box != null && !seen.clipped && focus != null) {
                motion.steady(gray, w, h, box)
                if (keepPending(now)) return State.FOCUSING
            }
            motion.reset()
            if (focus?.pass != FocusPass.SEARCH) focus = null
            if (box == null && !seen.visible && !hasSubject(gray, w, h)) {
                reset()
                return State.SEARCHING
            }
            val status = search(gray, w, h, box, now, State.SEARCHING)
            if (seen.visible && now - searchingSince >= 600) fixedLight?.recover()
            return if (clippedSince >= 0 && now - clippedSince >= 1_200)
                State.REPOSITION else status
        }
        if (trackingSince < 0) trackingSince = now
        val steady = motion.steady(gray, w, h, box)
        val request = focus
        val verified = request?.reused == true && lens.locked && lens.moving != true
        val stableLongEnough = stability.ready(now, steady, tripod = verified)
        if (!steady) {
            waitingFor = if (motion.outlineChanged) Wait.OUTLINE else Wait.MOTION
            exposure.reset()
            if (keepPending(now)) return State.FOCUSING
            if (request?.pass != FocusPass.SEARCH) focus = null
            if (now - trackingSince < 900) return State.STEADY
            return search(gray, w, h, box, now, State.STEADY)
        }
        breathingSince = -1L
        trackingSince = -1L
        searchingSince = -1L
        fun measure() = TripodFrame.measure(gray, w, h, box)
        val heldTime = if (fixedLight?.locked == true && lens.exposureLocked && lens.locked &&
            lens.moving != true) lens.timestamp else 0L
        fun start(pass: FocusPass, pointToAvoid: FocusTarget?): State {
            exposure.reset()
            exposure.stable(gray, w, box, focused = false, heldTimestamp = heldTime)
            val sweep = FocusSweep.plan(gray, w, h, seen.focusArea ?: box, pointToAvoid, rotation)
            val target = sweep?.targets?.first() ?: FocusTarget.locate(gray, w, h, box, pointToAvoid)
            focus = FocusRequest(target, now, pass, measure(), lens, sweep)
            return State.FOCUSING
        }
        if (request == null || request.pass == FocusPass.SEARCH ||
            request.pass == FocusPass.TEXT && request.sweep == null && seen.focusArea != null)
            return start(FocusPass.TEXT, avoid)
        val age = now - request.started
        if (age > 4_500) {
            waitingFor = Wait.TIMEOUT
            reset()
            return State.STEADY
        }
        if (request.pass == FocusPass.CONTINUOUS) {
            if (age < 600 || lens.moving == true || lens.scanning) return State.FOCUSING
        } else {
            // A stale successful callback cannot override a newer negative sensor result.
            val sent = request.dispatched
            val lostLock = lens.failedLock && sent != null && lens.receivedMs - sent >= 160 &&
                lens.timestamp > request.initial.timestamp
            val result = if (lostLock) FocusResult.FAILED else request.result
            if (result == null) request.observe(lens, now, ::measure)
            val moving = lens.moving == true || lens.scanning
            val contradicted = request.reused && (lens.focused == false || moving)
            if (contradicted) return start(FocusPass.RETRY, request.target)
            val waiting = (result == null && !(request.metadataConfirmed && lens.locked)) || moving
            if (waiting || result == FocusResult.FAILED) {
                exposure.stable(gray, w, box, focused = false)
                if (result != FocusResult.FAILED && age < 1_800 &&
                    (age < 1_200 || moving || request.frame == null ||
                        measure()?.matches(request.frame) != true)) return State.FOCUSING
                if (request.pass == FocusPass.TEXT) return start(FocusPass.RETRY, request.target)
                exposure.reset()
                focus = FocusRequest(request.target, now, FocusPass.CONTINUOUS, sweep = request.sweep)
                return State.FOCUSING
            }
        }

        // Avoid restarting AF every 4.5 s under flickering light. Only a
        // stationary compact sheet with fresh sharp print can use this path.
        val allowFlicker = age >= 1_200 && stableLongEnough && box.compact &&
            request.result == FocusResult.SUCCESS && measure() != null
        val lightStable = exposure.stable(gray, w, box, allowFlicker = allowFlicker,
            heldTimestamp = if (verified) heldTime else 0L)
        val lockReady = fixedLight?.ready(exposure, lightStable, now, lens.ae, lens.awb) != false
        waitingFor = when {
            !lightStable -> Wait.LIGHT
            !lockReady -> Wait.LIGHT_LOCK
            !stableLongEnough -> Wait.SETTLING
            else -> null
        }
        if (waitingFor != null) return State.EXPOSURE

        val finalFrame = measure()
        if (request.reused) {
            val distance = request.initial.distance
            val changedDistance = distance != null && lens.distance != null &&
                kotlin.math.abs(lens.distance - distance) > maxOf(.05f, distance * .03f)
            if (changedDistance || request.frame == null || finalFrame?.matches(request.frame) != true)
                return start(FocusPass.RETRY, request.target)
        }
        request.measured = finalFrame
        captured = PreviewSample(gray, w, box)
        return State.CAPTURE
    }

    private fun hasSubject(gray: IntArray, w: Int, h: Int): Boolean {
        var low = 255
        var high = 0
        for (y in h / 5 until h * 4 / 5 step 6) for (x in w / 5 until w * 4 / 5 step 6) {
            val v = gray[y * w + x]
            low = minOf(low, v)
            high = maxOf(high, v)
            if (high >= 85 && high - low >= 24) return true
        }
        return false
    }
}
