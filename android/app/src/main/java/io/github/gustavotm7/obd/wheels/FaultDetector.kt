package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlin.math.abs

/** A raw wheel frame kept for fault snapshots. */
class RawFrame(val tMs: Long, val wallMs: Long, val counts: IntArray, val raw: String)

enum class EventType {
    /** The wheel's signal is gone: marked invalid by the ABS module, or no pulses for 0.5 s while the others turn. */
    FAULT_ONSET,
    /** Already marked invalid in the first frames: a fault from before. */
    LATCHED_AT_START,
    /** No pulses for less than 0.5 s while the others advanced ≥ 3 in a frame. */
    STALL,
    /** The wheel counts again. */
    RESUMED,
    /** RL vs RR more than 2 % on a straight. */
    DEVIATION,
}

class WheelEvent(
    val type: EventType,
    val wheel: Int,
    /** Monotonic time of the event; for an onset, of the first frame without a signal. */
    val tMs: Long,
    val wallMs: Long,
    val message: String,
    /** Onset: average speed of the other wheels just before. */
    val speedKmh: Double? = null,
    /** Onset: this wheel's ratio to its axle partner in the 0.5 s before. */
    val ratioBefore: Double? = null,
    /** Onset: frames from 2 s before up to its confirmation. */
    val snapshot: List<RawFrame> = emptyList(),
    /** Resumed: how long the signal was gone. */
    val latchedMs: Long? = null,
    /** Resumed: whether the app cleared the ABS codes shortly before. */
    val afterClear: Boolean? = null,
)

/**
 * Wheel fault detection built around what this car's ABS module does (seen on the car): when it flags a wheel
 * sensor fault, that wheel's byte in 4B1 jumps to FF, "invalid", and stays there until the code is cleared or
 * the ignition is cycled. A healthy counter never shows FF.
 *
 * - FF in [flagFrames] frames in a row: one FAULT_ONSET, from the first of them, with a snapshot of the last 2 s;
 *   from then the wheel is LATCHED, which is not counted as more faults however long it lasts. It counts at any
 *   speed: a cable that breaks while the car stands is a fault too.
 * - FF from the very first frame on: LATCHED_AT_START, which is no new fault.
 * - A latched wheel that counts again: RESUMED, noting whether codes were just cleared.
 *
 * Besides, for a signal that is lost without the module saying so: the wheel does not move while the others do
 * (each ≥ 1 pulse, more than 5 km/h). For less than [onsetMs]: a STALL, if in some frame of it the others advanced
 * by ≥ 3; for longer: a FAULT_ONSET as well.
 *
 * Deviation (RL vs RR > 2 % on a straight, FL/FR within 1 %, over 2 s, ≥ 20 km/h, for half a second) is paused while
 * any of this is open and for 2.5 s after, because the 2 s window still holds it.
 */
class FaultDetector(
    private val onsetMs: Long = 500,
    private val flagFrames: Int = 3,
    private val movingKmh: Double = 5.0,
    private val stallOthersPulses: Int = 3,
    private val straightTolerance: Double = 0.01,
    private val deviationLimit: Double = 0.02,
    private val minDeviationKmh: Double = 20.0,
    private val snapshotMs: Long = 2000,
    /** A deviation must last: one jump, as at the start of a fault, is none. */
    private val deviationMs: Long = 500,
) {
    private class Episode(val startT: Long, val startWall: Long, val speeds: DoubleArray?, val pulses: LongArray?) {
        /** The module marks the wheel as invalid, in so many frames so far. */
        var flags = 0
        var bigStep = false // others advanced ≥ 3 in some frame
        var latched = false
        /** Time without a signal that was really observed: breaks without frames are not counted. */
        var goneMs = 0L
    }

    private val episodes = arrayOfNulls<Episode>(4)
    private val counted = BooleanArray(4) // the wheel had a valid counter in this run
    private val recent = ArrayDeque<RawFrame>()
    private var lastSpeeds: DoubleArray? = null
    private var lastPulses: LongArray? = null
    private var quietUntil = 0L
    private var deviationActive = false
    private var deviationSince: Long? = null

    /** Monotonic time of the last ABS code clear, set by the monitor. */
    @Volatile var lastClearMs: Long = Long.MIN_VALUE

    fun latched(wheel: Int) = episodes[wheel]?.latched == true
    fun anyLatched() = episodes.any { it?.latched == true }

    /** True while any episode is open (pending or latched): frames are left out of ratios. */
    fun anyOpen() = episodes.any { it != null }

    /** True while a pending episode (not yet stall or onset) is open. */
    fun anyPending() = episodes.any { it != null && !it.latched }

    val deviating get() = deviationActive

    fun onStep(s: SpeedStep, wallMs: Long, raw: String): List<WheelEvent> {
        val out = mutableListOf<WheelEvent>()
        recent.addLast(RawFrame(s.tMs, wallMs, s.counts, raw))
        while (recent.isNotEmpty() && s.tMs - recent.first().tMs > snapshotMs + onsetMs + 500) recent.removeFirst()
        if (!s.reset) for (ep in episodes) if (ep != null) ep.goneMs += s.gapMs

        for (i in 0 until 4) if (s.invalid[i]) flagged(i, s, wallMs)?.let { out += it } else counting(i, s, wallMs, out)
        deviation(s, wallMs)?.let { out += it }

        // Remember the speeds from before an episode opened, for the onset report. A wheel that
        // stays latched does not block this for the others.
        if (s.speeds != null && !anyPending()) {
            lastSpeeds = s.speeds.copyOf()
            lastPulses = s.windowPulses?.copyOf()
        }
        return out
    }

    /** The counter says "invalid". */
    private fun flagged(i: Int, s: SpeedStep, wallMs: Long): WheelEvent? {
        // If the pulses stopped before the module noticed, it is the same fault.
        val ep = episodes[i] ?: Episode(s.tMs, wallMs, lastSpeeds, lastPulses).also { episodes[i] = it }
        ep.flags++
        if (ep.latched || ep.flags < flagFrames) return null
        ep.latched = true
        return if (counted[i]) onset(i, ep, s.tMs) else WheelEvent(EventType.LATCHED_AT_START, i, ep.startT, ep.startWall, "${WHEELS[i]} already latched at the start: a fault from before")
    }

    private fun counting(i: Int, s: SpeedStep, wallMs: Long, out: MutableList<WheelEvent>) {
        counted[i] = true
        val ep = episodes[i]
        val d = s.deltas
        if (ep != null && (ep.flags > 0 || (d != null && d[i] > 0))) {
            if (ep.latched) {
                val afterClear = s.tMs - lastClearMs in 0..60_000
                out += WheelEvent(
                    EventType.RESUMED, i, s.tMs, wallMs,
                    "${WHEELS[i]} counts again after %.1f s".format(Locale.US, ep.goneMs / 1000.0) + if (afterClear) " (codes cleared)" else " (no code clear seen)",
                    latchedMs = ep.goneMs, afterClear = afterClear,
                )
            } else if (ep.bigStep) {
                out += WheelEvent(EventType.STALL, i, ep.startT, ep.startWall, "${WHEELS[i]} stall (${ep.goneMs} ms)")
            }
            episodes[i] = null
            quietUntil = s.tMs + 2500
            return
        }
        if (d == null || d[i] > 0 || !s.counted[i]) return
        val others = (0 until 4).filter { it != i && !s.invalid[it] }
        if (others.size < 2) return
        if (ep == null) {
            if (others.all { d[it] >= 1 } && (lastSpeeds?.let { ls -> others.map { ls[it] }.average() > movingKmh } == true)) {
                episodes[i] = Episode(s.tMs, wallMs, lastSpeeds, lastPulses).also { it.bigStep = others.all { o -> d[o] >= stallOthersPulses } }
            }
        } else if (!ep.latched) {
            if (others.all { d[it] >= stallOthersPulses }) ep.bigStep = true
            val ref = s.speeds ?: lastSpeeds
            if (ep.goneMs >= onsetMs && ref != null && others.all { ref[it] > movingKmh }) {
                ep.latched = true
                out += onset(i, ep, s.tMs)
            }
        }
    }

    private fun deviation(s: SpeedStep, wallMs: Long): WheelEvent? {
        val ls = s.longSpeeds
        val front = if (ls == null || anyOpen() || s.tMs < quietUntil) 0.0 else (ls[FL] + ls[FR]) / 2
        if (ls == null || front < minDeviationKmh || ls[FR] <= 0 || ls[RR] <= 0 || abs(ls[FL] / ls[FR] - 1) > straightTolerance) {
            deviationSince = null
            return null
        }
        val dev = ls[RL] / ls[RR] - 1
        if (abs(dev) <= deviationLimit) deviationSince = null else if (deviationSince == null) deviationSince = s.tMs
        if (!deviationActive && deviationSince.let { it != null && s.tMs - it >= deviationMs }) {
            deviationActive = true
            return WheelEvent(EventType.DEVIATION, RL, s.tMs, wallMs, "RL vs RR %+.1f %% on a straight at %s".format(Locale.US, dev * 100, shown(front, "km/h")))
        }
        if (abs(dev) < deviationLimit * 0.75) deviationActive = false
        return null
    }

    private fun onset(i: Int, ep: Episode, now: Long): WheelEvent {
        val others = (0 until 4).filter { it != i && !latched(it) }
        val speed = ep.speeds?.let { b -> others.map { b[it] }.average() }
        val partner = when (i) { FL -> FR; FR -> FL; RL -> RR; else -> RL }
        val ratio = ep.pulses?.let { p -> if (p[partner] > 0) p[i].toDouble() / p[partner] else null }
        val snap = recent.filter { it.tMs >= ep.startT - snapshotMs && it.tMs <= now }
        val msg = "${WHEELS[i]} fault at " + (speed?.let { shown(it, "km/h") } ?: "unknown speed") +
            (ratio?.let { " (${WHEELS[i]}/${WHEELS[partner]} %.3f just before)".format(Locale.US, it) } ?: "") +
            if (ep.flags > 0) ": marked invalid by the ABS module" else ": no pulses any more"
        return WheelEvent(EventType.FAULT_ONSET, i, ep.startT, ep.startWall, msg, speed, ratio, snap)
    }
}
