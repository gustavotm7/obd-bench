package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.can.CanMonitor
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.LinkLostException
import io.github.gustavotm7.obd.elm.NotConnectedException
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.WheelConfig
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One point of the 30 s chart. */
class HistPoint(val tMs: Long, val kmh: DoubleArray)

data class WheelState(
    val running: Boolean = false,
    val stopping: Boolean = false,
    val status: String = "Stopped",
    /** Null while no frames come in: an old speed is not the car's. */
    val speeds: DoubleArray? = null,
    /** Wheel counter frozen by the ABS module after a fault. */
    val latched: BooleanArray = BooleanArray(4),
    val deviating: Boolean = false,
    val framesPerS: Double = 0.0,
    val windows: Int = 0,
    val onsets: IntArray = IntArray(4),
    val stalls: IntArray = IntArray(4),
    /** Newest first. */
    val events: List<WheelEvent> = emptyList(),
    val history: List<HistPoint> = emptyList(),
    val nowMs: Long = 0,
    /** Live report while running, final report after stopping. */
    val report: DriveReport? = null,
    val circumferenceM: Double = 2.0,
    /** Front-wheel average over the last 2 s, for calibration. */
    val frontKmh2s: Double? = null,
    val error: String? = null,
    /** Set on a fault onset until the user reads or clears the codes. */
    val promptAbs: WheelEvent? = null,
    /** The car's own speed is read in between, to calibrate the tyres. */
    val calibrating: Boolean = false,
    /** The last speed that the car told, and what all of them say about the tyres. */
    val carKmh: Double? = null,
    val calibration: ObdCalibration.Estimate? = null,
)

/**
 * Runs the wheel speed monitor: ATMA windows on the profile's wheel ID, speeds, fault events,
 * the drive report, and logging. One instance per app; survives screen changes.
 *
 * A run goes on until [stop]. If the adapter refuses a command, starts again or loses the connection,
 * the run tries again: on the road nobody can look after it. Only if that does not help, it ends by
 * itself, and says so ([WheelState.error], [DriveReport.endedBy]).
 */
class WheelMonitor(
    private val scope: CoroutineScope,
    private val session: ElmSession,
    private val logger: SessionLogger,
    private var profile: VehicleProfile,
    circumferenceM: Double,
    private val monoClock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = 1500,
    /** Commands that put the adapter back to normal. */
    private val restore: () -> List<String> = { profile.initCommands },
    /** Connects to the same adapter once more. True: connected, false: not yet, null: there is nothing to connect to. */
    private val reconnect: suspend () -> Boolean? = { null },
    /** The car's own speed (PID 0D), or null. */
    private val carSpeed: suspend () -> Double? = { null },
    /** Rows for the log at the beginning of each run: what is fitted. */
    private val notes: () -> List<String> = { emptyList() },
    /** A run has ended, with its report. */
    private val onEnd: suspend (DriveReport) -> Unit = {},
    /** A run has begun, for what must go on with the screen off. */
    private val onStart: () -> Unit = {},
) {
    /** False for vehicles without a wheel-counter mapping; then nothing can be started. */
    val supported get() = profile.wheels != null
    private var cfg = config()
    private val canMonitor = CanMonitor(session, logger, monoClock)
    private var calc = PulseSpeedCalculator(cfg, circumferenceM)

    private val _state = MutableStateFlow(WheelState(circumferenceM = circumferenceM))
    val state: StateFlow<WheelState> = _state.asStateFlow()

    /** Called on the monitor thread for every new fault onset (e.g. to post a notification). */
    @Volatile var onFault: ((WheelEvent) -> Unit)? = null

    @Volatile private var keepRunning = false
    private var job: Job? = null

    // Per-run state, touched only from the monitor coroutine (and [process] in tests).
    private var detector = FaultDetector()
    private var check = FrameCheck(cfg)
    private var report = newReport(0)
    private val history = ArrayDeque<HistPoint>()
    private val events = ArrayDeque<WheelEvent>()
    private val onsets = IntArray(4)
    private val stalls = IntArray(4)
    private var prompt: WheelEvent? = null
    private var lastPublish = 0L
    private var lastSpeedLog = 0L
    private var lastHist = 0L
    private var fpsFrames = 0
    private var fpsStart = 0L
    private var fps = 0.0
    private var lastStep: SpeedStep? = null
    private var shown: DoubleArray? = null
    private var shownAt = 0L
    @Volatile private var lastClearMs = Long.MIN_VALUE
    @Volatile private var calibrating = false
    @Volatile private var carKmh: Double? = null
    private val calibration = ObdCalibration()
    private var asked: Pair<Double, Double>? = null // the car's speed, and the front wheels' just before

    val isRunning get() = job?.isActive == true

    /** Running, and with something in it that must not be lost. */
    val recordsDrive get() = isRunning && _state.value.report?.worthKeeping == true

    /** Waits for the end of the run, if there is one. */
    suspend fun join() { job?.join() }

    /** Waits for a run that was told to stop; it ends with its current window. */
    suspend fun awaitStopped() { if (!keepRunning) join() }

    private fun newReport(startWall: Long) = DriveReportBuilder(startWall, calc)
    private fun config() = profile.wheels ?: WheelConfig("000", listOf(0, 1, 2, 3), listOf(1, 1, 1, 1), 1, 2.0)

    /** Another car. A run on the last one ends first. */
    suspend fun use(p: VehicleProfile, circumferenceM: Double) {
        stop()
        join()
        profile = p
        cfg = config()
        calc = PulseSpeedCalculator(cfg, circumferenceM)
        calibration.clear() // other tyres
        resetRun(0)
        _state.value = WheelState(circumferenceM = circumferenceM)
    }

    fun setCircumference(m: Double) {
        calc.circumferenceM = m
        _state.value = _state.value.copy(circumferenceM = m)
        logger.log(Source.SYS, name = "circumference", value = "%.4f".format(Locale.US, m), unit = "m")
    }

    /** Tell the detector that ABS codes were just cleared, so a resume is credited to it. */
    fun codesCleared() {
        lastClearMs = monoClock()
        detector.lastClearMs = lastClearMs
        dismissPrompt()
    }

    fun dismissPrompt() {
        prompt = null
        _state.value = _state.value.copy(promptAbs = null)
    }

    /** Reads the car's own speed between the windows, until switched off. The recording goes on. */
    fun calibrate(on: Boolean) {
        calibrating = on
        carKmh = null
        _state.update { it.copy(calibrating = on, carKmh = null) }
    }

    private fun front() = lastStep?.longSpeeds?.let { (it[FL] + it[FR]) / 2 }

    /** After a window: was the speed steady since the car told its own? Then asks again. */
    private suspend fun askTheCar() {
        val now = front() ?: return
        asked?.let { (car, before) -> calibration.add(car, before, now, calc.circumferenceM) }
        asked = null
        val car = try { carSpeed() } catch (e: LinkLostException) { throw e } catch (_: IOException) { null } ?: return
        asked = car to now
        carKmh = car
    }

    fun start() {
        if (isRunning) return
        if (!supported) {
            _state.value = _state.value.copy(error = "${profile.displayName} has no wheel-speed mapping yet")
            return
        }
        if (session.state.value !is SessionState.Ready) {
            _state.value = _state.value.copy(error = "Connect to the adapter first")
            return
        }
        keepRunning = true
        // At once: whoever looks at the state now must not see the last run.
        _state.value = WheelState(running = true, status = "Starting…", circumferenceM = calc.circumferenceM, calibration = calibration.estimate())
        job = scope.launch { run() }
        onStart()
    }

    /** Stops after the current window (≤ 1.5 s) so the adapter is never left monitoring. */
    fun stop() {
        if (!isRunning) return
        keepRunning = false
        _state.value = _state.value.copy(stopping = true, status = "Stopping…")
    }

    /** Starts a fresh run's state. Public for replaying recorded logs in tests. */
    fun resetRun(startWall: Long) {
        calc.reset()
        detector = FaultDetector().also { it.lastClearMs = lastClearMs }
        check = FrameCheck(cfg)
        report = newReport(startWall)
        history.clear(); events.clear(); onsets.fill(0); stalls.fill(0); prompt = null
        fpsFrames = 0; fpsStart = monoClock(); fps = 0.0; lastStep = null; shown = null
    }

    private suspend fun run() {
        val start = wallClock()
        resetRun(start)
        canMonitor.invalidate()
        logger.log(Source.SYS, name = "wheel_monitor_start", id = cfg.canId, value = "%.4f".format(Locale.US, calc.circumferenceM), unit = "m")
        logger.add(notes())

        var error: String? = null
        session.holdFastLink(true)
        try {
            var refused = 0
            var heard = false
            var setUp = false
            while (keepRunning) {
                try {
                    // After a restart the adapter does not know the car's protocol any more either.
                    if (setUp) for (c in restore()) session.command(c)
                    setUp = false
                    calc.windowStarts()
                    val r = canMonitor.window(cfg.canId, windowMs) { frame, t -> process(frame.data, frame.rawData, t, wallClock()) }
                    report.windows++
                    if (r.frames > 0) {
                        refused = 0
                        heard = true
                        if (calibrating) askTheCar() else asked = null
                    } else {
                        nothing("No ${cfg.canId} frames: is the ignition on?")
                        setUp = r.endedByAdapter
                        if (r.endedByAdapter) delay(PAUSE_MS)
                    }
                } catch (e: IOException) {
                    logger.log(Source.SYS, name = "wheel_monitor_trouble", rawHex = e.text)
                    canMonitor.invalidate()
                    if (e is LinkLostException || e is NotConnectedException) {
                        if (!comeBack()) throw e
                    } else {
                        // An adapter that never listened will not start to; one that did just needs a moment.
                        if (++refused >= if (heard) MAX_REFUSED else 3) throw e
                        nothing("The adapter does not listen, trying again…")
                        setUp = true
                        delay(PAUSE_MS)
                    }
                }
            }
        } catch (e: Exception) {
            error = e.text
            logger.log(Source.SYS, name = "wheel_monitor_error", rawHex = error)
        } finally {
            session.holdFastLink(false)
        }

        calibrating = false
        // Clear the ATCRA filter and CAF0 so the terminal and OBD work normally again.
        if (session.state.value is SessionState.Ready) {
            runCatching { for (c in restore()) session.command(c) }
        }
        // Told to stop meanwhile: then nothing is missing.
        if (!keepRunning) error = null
        val final = report.build().copy(endedBy = error)
        logReport(final)
        if (check.damaged > 0) logger.log(Source.SYS, name = "damaged_frames", id = cfg.canId, value = check.damaged.toString())
        logger.log(Source.SYS, name = "wheel_monitor_stop", rawHex = error ?: "")
        onEnd(final)
        _state.value = _state.value.copy(
            running = false, stopping = false, report = final, error = error, speeds = null, calibrating = false,
            status = if (error != null) "Stopped: $error" else "Stopped",
        )
    }

    /** No frames at the moment, for the reason in [status]. */
    private fun nothing(status: String) {
        lastStep = null
        shown = null
        publish(force = true, status = status)
    }

    /** The connection is gone. Waits until it is back; false if the user ended it, or it stays away. */
    private suspend fun comeBack(): Boolean {
        withTimeoutOrNull(2_000) { session.state.first { it !is SessionState.Ready } }
        val end = monoClock() + AWAY_MS
        while (keepRunning && monoClock() < end) {
            nothing("Connection lost, connecting again…")
            when (session.state.value) {
                is SessionState.Ready -> return true
                is SessionState.Connecting, is SessionState.Initialising -> delay(PAUSE_MS)
                SessionState.Disconnected -> return false
                is SessionState.Failed -> if (!(reconnect() ?: return false)) delay(5 * PAUSE_MS)
            }
        }
        return false
    }

    /** Handles one wheel frame. [t] is monotonic ms. Public so recorded logs can be replayed. */
    fun process(data: IntArray, raw: String, t: Long, wall: Long) {
        val counts = check.counts(data) ?: return
        val step = calc.onFrame(t, counts)
        val fired = detector.onStep(step, wall, raw)
        report.onStep(step, fired, detector)
        lastStep = step
        for (e in fired) onEvent(e)

        fpsFrames++
        if (t - fpsStart >= 3000) {
            fps = fpsFrames * 1000.0 / (t - fpsStart)
            fpsFrames = 0
            fpsStart = t
        }

        // After a break the calculation begins anew. That is no reason to blink.
        if (step.speeds != null) { shown = step.speeds; shownAt = t } else if (t - shownAt > 1000) shown = null

        step.speeds?.let { sp ->
            if (t - lastSpeedLog >= 500) {
                lastSpeedLog = t
                for (i in 0 until 4) {
                    logger.log(
                        Source.CALC, id = cfg.canId, name = "${WHEELS[i]}_speed",
                        rawHex = if (detector.latched(i)) "latched" else "",
                        value = "%.2f".format(Locale.US, sp[i]), unit = "km/h",
                    )
                }
            }
            if (t - lastHist >= 100) {
                lastHist = t
                history.addLast(HistPoint(t, sp.copyOf()))
                while (history.isNotEmpty() && t - history.first().tMs > 30_000) history.removeFirst()
            }
        }
        publish(force = fired.isNotEmpty())
    }

    private fun onEvent(e: WheelEvent) {
        when (e.type) {
            EventType.FAULT_ONSET -> {
                onsets[e.wheel]++
                prompt = e
                logger.log(
                    Source.FAULT, id = cfg.canId, name = "onset_${WHEELS[e.wheel]}",
                    value = e.speedKmh?.let { "%.1f".format(Locale.US, it) } ?: "", unit = "km/h",
                    rawHex = e.message, timestampMs = e.wallMs,
                )
                // The last 2 s of all four counters at full rate, up to the confirmation.
                for (f in e.snapshot) {
                    logger.log(
                        Source.FAULT, id = cfg.canId, name = "onset_frame",
                        rawHex = f.raw, value = (f.tMs - e.tMs).toString(), unit = "ms_from_onset",
                        timestampMs = f.wallMs,
                    )
                }
                onFault?.invoke(e)
            }
            EventType.LATCHED_AT_START -> prompt = e
            EventType.STALL -> stalls[e.wheel]++
            EventType.RESUMED, EventType.DEVIATION -> Unit
        }
        if (e.type != EventType.FAULT_ONSET) {
            logger.log(Source.ALARM, id = cfg.canId, name = e.type.name, value = e.message, timestampMs = e.wallMs)
        }
        events.addFirst(e)
        while (events.size > 30) events.removeLast()
    }

    /** UI updates at most 10 times a second. */
    private fun publish(force: Boolean = false, status: String? = null) {
        val now = monoClock()
        if (!force && now - lastPublish < 100) return
        lastPublish = now
        val s = lastStep
        val ls = s?.longSpeeds
        val latched = BooleanArray(4) { detector.latched(it) }
        _state.value = _state.value.copy(
            running = true,
            status = status ?: ("Monitoring ${cfg.canId} · %.0f frames/s".format(Locale.US, fps) +
                if (latched.any { it }) " · ${WHEELS.filterIndexed { i, _ -> latched[i] }.joinToString("/")} latched by ABS" else ""),
            speeds = shown?.copyOf(),
            latched = latched,
            deviating = detector.deviating,
            framesPerS = fps,
            windows = report.windows,
            onsets = onsets.copyOf(),
            stalls = stalls.copyOf(),
            events = events.toList(),
            history = history.toList(),
            nowMs = now,
            report = report.build(),
            frontKmh2s = ls?.let { (it[FL] + it[FR]) / 2 },
            error = null,
            promptAbs = prompt,
            calibrating = calibrating,
            carKmh = carKmh,
            calibration = calibration.estimate(),
        )
    }

    private fun logReport(r: DriveReport) {
        for ((k, v) in r.lines()) logger.log(Source.REPORT, id = cfg.canId, name = k.trim(), value = v)
        logger.log(Source.REPORT, id = cfg.canId, name = "Verdict", value = r.verdict())
    }

    private companion object {
        const val PAUSE_MS = 500L

        /** Windows in a row that the adapter refused, before a run that had frames ends: at least 10 s. */
        const val MAX_REFUSED = 20

        /** How long a lost connection is waited for. */
        const val AWAY_MS = 5 * 60_000L
    }
}
