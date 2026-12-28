package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** One fault onset as it appears in the report. */
data class FaultSummary(
    val wheel: Int, val wallMs: Long, val speedKmh: Double?, val ratioBefore: Double?, val latchedS: Double?, val afterClear: Boolean?,
    val since: Since? = null,
)

/** How far the wheel had come when the fault began: since the codes were cleared, or since the recording began. */
data class Since(
    val clear: Boolean,
    val seconds: Double,
    /** Turns of this wheel. [estimated] of them were not counted: short times without frames, by the speed after them. */
    val turns: Double,
    val estimated: Double,
    val km: Double,
    /** Longer times without frames. How far the car went in them is not known, and not in the numbers. */
    val unseenS: Double = 0.0,
) {
    /** "after 952 turns, 1.9 km": how far it had come, for a table. */
    fun short(): String = "after %.0f turns, ".format(Locale.US, turns) + shown(km, "km", 1)

    fun text(): String = "after ${if (seconds < 100) "%.0f s".format(Locale.US, seconds) else "%.0f min".format(Locale.US, seconds / 60)}, " +
        (if (unseenS > 0) "at least " else "") + "${shown(km, "km", 2)}, %.0f wheel turns".format(Locale.US, turns) +
        (if (estimated >= 1) " (%.0f estimated)".format(Locale.US, estimated) else "") + (if (clear) " since the clear" else " of recording") +
        if (unseenS > 0) " (%.0f s of it not recorded)".format(Locale.US, unseenS) else ""
}

/** Summary of one wheel-monitor run. Ratios are null when there was not enough data. */
data class DriveReport(
    val startWallMs: Long,
    val durationS: Double,
    val frames: Long,
    val framesPerS: Double,
    val windows: Int,
    val gaps: Int,
    val longestGapMs: Long,
    val resets: Int,
    val faults: List<FaultSummary>,
    val latchedS: DoubleArray,
    val stalls: IntArray,
    val deviations: Int,
    val straightS: Double,
    val rlRrStraight: Double?,
    val flFrStraight: Double?,
    val rlRrLeft: Double?,
    val rlRrRight: Double?,
    val lowSpeedSegments: Int,
    val lowSpeedS: Double,
    val distanceKm: Double,
    val maxKmh: Double,
    val circumferenceM: Double,
    /** Within [durationS], time without frames: a fault in it was seen only if it was still there afterwards. */
    val missedS: Double = 0.0,
    /** Distance and time at 95 km/h or more. */
    val fastKm: Double = 0.0,
    val fastS: Double = 0.0,
    /** Why the run ended by itself; null when it was stopped. */
    val endedBy: String? = null,
    /** Wheels already marked invalid when the recording began: an old fault, not one of [faults]. */
    val latchedAtStart: List<Int> = emptyList(),
    /** One wheel turn of each wheel (FL, FR, RL, RR); null while nothing could be measured. */
    val rings: List<RingProfile>? = null,
) {
    /** The time that was really recorded. */
    val recordedS: Double get() = durationS - missedS

    val onsets: IntArray get() = IntArray(4) { w -> faults.count { it.wheel == w } }

    /** A real drive, or one with a fault: opening the page again must not start over and lose it. */
    val worthKeeping: Boolean get() = distanceKm >= 0.5 || faults.isNotEmpty()

    fun lines(): List<Pair<String, String>> {
        fun r(v: Double?) = v?.let { "%.4f".format(Locale.US, it) } ?: "—"
        fun perWheel(a: IntArray) = WHEELS.indices.joinToString("  ") { "${WHEELS[it]} ${a[it]}" }
        val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
        val out = mutableListOf(
            "Start" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(startWallMs)),
            "Duration" to time(durationS),
            "Not recorded" to time(missedS),
            "Ended by itself" to endedBy.orEmpty(),
            "Distance" to "${shown(distanceKm, "km", 2)} (max ${shown(maxKmh, "km/h")})",
            "Frames" to "$frames (%.1f /s)".format(Locale.US, framesPerS),
            "Monitor windows" to windows.toString(),
            "Gaps > 100 ms" to "$gaps (longest $longestGapMs ms, $resets counter resets)",
            "Fault onsets" to perWheel(onsets),
            "At the start" to latchedAtStart.joinToString { WHEELS[it] } + " already latched",
        )
        if (latchedAtStart.isEmpty()) out.removeAll { it.first == "At the start" }
        if (missedS < 1) out.removeAll { it.first == "Not recorded" }
        if (endedBy == null) out.removeAll { it.first == "Ended by itself" }
        faults.forEachIndexed { n, f ->
            out += "  Fault ${n + 1}" to "${WHEELS[f.wheel]} at ${clock.format(Date(f.wallMs))}, " +
                (f.speedKmh?.let { shown(it, "km/h") } ?: "speed unknown") +
                (f.ratioBefore?.let { ", ratio before %.3f".format(Locale.US, it) } ?: "") +
                (f.since?.let { ", " + it.text() } ?: "") +
                (f.latchedS?.let { ", latched %.0f s".format(Locale.US, it) + if (f.afterClear == true) " until code clear" else " (resumed by itself)" } ?: ", still latched")
        }
        out += listOf(
            "Latched by ABS module" to WHEELS.indices.joinToString("  ") { "${WHEELS[it]} %.0f s".format(Locale.US, latchedS[it]) },
            "Above ${shown(FAST_KMH, "km/h")}" to "%.0f s, ".format(Locale.US, fastS) + shown(fastKm, "km", 1),
            "Stalls (< 0.5 s)" to perWheel(stalls),
            "Deviation alarms" to deviations.toString(),
            "Time on straights" to "%.0f s".format(Locale.US, straightS),
            "RL/RR on straights" to r(rlRrStraight),
            "FL/FR on straights" to r(flFrStraight),
            "RL/RR in left turns" to r(rlRrLeft),
            "RL/RR in right turns" to r(rlRrRight),
            "One wheel turn, step" to ringText { "%.2f".format(Locale.US, abs(it.step)) } + " pulses",
            "Once per turn" to ringText { "%.2f".format(Locale.US, it.once) } + " pulses",
            "Low-speed segments" to "$lowSpeedSegments (%.0f s below ${shown(10.0, "km/h")} while moving)".format(Locale.US, lowSpeedS),
            "Circumference" to "%.3f m".format(Locale.US, circumferenceM),
        )
        return out
    }

    private fun ringText(of: (RingProfile) -> String) = rings?.joinToString("  ") { "${WHEELS[it.wheel]} ${of(it)}" } ?: "—"

    /** The ring of [wheel], as far as it was measured. */
    fun ring(wheel: Int): RingProfile? = rings?.get(wheel)

    /**
     * What the faults have in common, once there are three after a code clear: as many wheel turns each time,
     * while the time differs, points to a part that turns with the wheel.
     */
    fun sameTurns(): String? {
        val s = faults.filter { it.wheel == RL }.mapNotNull { it.since }.filter { it.clear && it.unseenS == 0.0 }
        if (s.size < 3) return null
        fun spread(v: List<Double>) = v.average().let { m -> kotlin.math.sqrt(v.sumOf { (it - m) * (it - m) } / v.size) / m }
        val turns = s.map { it.turns }
        val time = s.map { it.seconds }
        if (spread(turns) > 0.15 || spread(time) < 1.5 * spread(turns)) return null
        return "Faults after a similar number of wheel turns (%.0f to %.0f), at different times (%.0f to %.0f s): ".format(Locale.US, turns.min(), turns.max(), time.min(), time.max()) +
            "a part that turns with the wheel, not the wiring."
    }

    /** "The RL ring has an uneven gap": the result about the rings, which is another one than that about faults. Null: none is bad, as far as it was measured. */
    fun ringResult(): String? = rings?.filter { it.bad }?.joinToString(" and ") { "the ${WHEELS[it.wheel]} ring ${if (it.shape == RingProfile.Shape.STEP) "has an uneven gap" else "is off centre"}" }?.ifEmpty { null }

    /** What a bad ring looks like, and what that means. */
    fun ringDetail(): String? = rings?.filter { it.bad }?.joinToString(" ") { p ->
        val w = WHEELS[p.wheel]
        val rest = rings.filter { it.wheel != p.wheel }.maxOf { abs(it.step) }
        if (p.shape == RingProfile.Shape.STEP) {
            // The spacing of the teeth, not the air gap: sensor and spacer have no part in it.
            "$w: one gap between two teeth is wider than the rest" + (p.extraGapMm?.let { ", by about ${shown(it, "mm", 1)} (± ${numberShown(RingProfile.GAP_ERROR_MM, "mm", 1)})" } ?: "") +
                ". Step %.2f pulses in every turn, other wheels ≤ %.2f.".format(Locale.US, abs(p.step), rest)
        } else {
            "$w: a smooth wave of %.1f pulses in every turn: ring or hub off centre.".format(Locale.US, p.once * 2)
        }
    }?.ifEmpty { null }

    /** Whether the drive says anything about a fault that comes at speed: null if it does, else what is missing. */
    fun tooShort(): String? = when {
        faults.isNotEmpty() || fastKm >= NEEDED_KM -> null
        fastS < 1 -> "Too short to judge the fault: never above ${shown(FAST_KMH, "km/h")}"
        else -> "Too short to judge the fault: only ${if (fastS < 60) "%.0f s".format(Locale.US, fastS) else shown(fastKm, "km", 1)} above ${shown(FAST_KMH, "km/h")}"
    }

    /** In a few words, for a list. */
    fun ringState(wheel: Int): String = when (ring(wheel)?.shape) {
        RingProfile.Shape.STEP -> "step of %.2f pulses".format(Locale.US, abs(ring(wheel)!!.step))
        RingProfile.Shape.WAVE -> "wave of %.2f pulses".format(Locale.US, ring(wheel)!!.once * 2)
        RingProfile.Shape.FLAT -> "healthy (%.2f)".format(Locale.US, abs(ring(wheel)!!.step))
        RingProfile.Shape.UNKNOWN, null -> "too short to tell"
    }

    private fun time(s: Double) = "%d min %02d s".format(Locale.US, s.toLong() / 60, s.toLong() % 60)

    fun toText(): String = "Wheel speed report\n" + lines().joinToString("\n") { "${it.first}: ${it.second}" }

    /** One-line verdict for the top of the report. */
    fun verdict(): String {
        val part = listOfNotNull(
            tooShort(),
            endedBy?.let { "The recording ended by itself after ${time(durationS)}: $it" },
            if (missedS >= 1) "${time(missedS)} not recorded" else null,
        )
        return (listOf(seen()) + part).joinToString(". ")
    }

    private fun seen(): String {
        val problems = mutableListOf<String>()
        latchedAtStart.forEach { problems += "${WHEELS[it]} already latched at the start" }
        WHEELS.indices.forEach { i ->
            val f = faults.filter { it.wheel == i }
            if (f.isNotEmpty()) {
                problems += "${WHEELS[i]} ${f.size} fault(s) at " +
                    f.joinToString(", ") { x -> x.speedKmh?.let { numberShown(it, "km/h") } ?: "?" } + " " + unitShown("km/h")
            }
            if (stalls[i] > 0) problems += "${WHEELS[i]} ${stalls[i]} stall(s)"
        }
        if (deviations > 0) problems += "$deviations deviation alarm(s)"
        val ratio = rlRrStraight
        if (ratio != null && (ratio < 0.98 || ratio > 1.02)) problems += "RL/RR %.3f on straights".format(Locale.US, ratio)
        val ratioText = ratio?.let { ". RL/RR on straights %.3f".format(Locale.US, it) } ?: ""
        val ring = ringResult()
        return when {
            // Two results: a drive without a fault does not make a bad ring a good one.
            ring != null && faults.isEmpty() -> "No fault this drive, but $ring. Not fixed" + (if (problems.isEmpty()) "" else ". " + problems.joinToString(" · ")) + ratioText
            problems.isEmpty() -> if (ratio == null) "No faults seen (not enough straight driving for the RL/RR ratio)" else "No faults seen$ratioText"
            else -> problems.joinToString(" · ") + (if (faults.isNotEmpty()) ratioText else "") + (ring?.let { ". " + it.replaceFirstChar(Char::uppercase) } ?: "")
        }
    }

    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)

    companion object {
        /** The faults on this car came mostly above 95 km/h, but also at 66, 68 and 52. */
        const val FAST_KMH = 95.0

        /** So far at that speed without a fault says something. */
        const val NEEDED_KM = 20.0
    }
}

/**
 * Builds a [DriveReport] frame by frame.
 *
 * Straight / left / right is decided per frame from the 2 s speeds, at ≥ [minClassifyKmh]:
 * FL/FR within 1 % is straight; FL slower than FR (inner wheel) is a left turn. The pulse ratios
 * are sums of pulses over those frames, like the offline analysis. Frames during a freeze
 * episode are left out of the ratios: a pending episode's frames are held back and kept only if
 * it turns out to be a short stall; a latched wheel's frames are dropped.
 * A low-speed segment is ≥ 1 s with the average wheel speed between 0.5 and 10 km/h.
 */
class DriveReportBuilder(
    private val startWallMs: Long,
    private val calc: PulseSpeedCalculator,
    private val minClassifyKmh: Double = 20.0,
    private val straightTolerance: Double = 0.01,
    private val lowSpeedKmh: Double = 10.0,
) {
    /** What a wheel has done since the codes were cleared, or since the start. */
    private class Way(var clear: Boolean, var fromMs: Long) {
        var pulses = 0L
        /** Time without frames whose pulses are not known (yet). */
        var openMs = 0L
        var estimatedTurns = 0.0
        var unseenMs = 0L
    }

    private val ways = arrayOfNulls<Way>(4)
    private var seenClear = Long.MIN_VALUE
    private val atStart = mutableListOf<Int>()
    private val rings = RingCheck(calc.cfg)
    private var frames = 0L
    private var firstT = -1L
    private var lastT = -1L
    private var gaps = 0
    private var longestGap = 0L
    private var resets = 0
    var windows = 0
    private val faults = mutableListOf<FaultSummary>()
    private val latchedMs = LongArray(4)
    private val episodeLatchedMs = LongArray(4) // latched time of each wheel's current fault
    private val stalls = IntArray(4)
    private var deviations = 0

    private class Bins {
        val straight = LongArray(4)
        var straightMs = 0L
        val left = LongArray(4)
        val right = LongArray(4)
        fun addTo(o: Bins) {
            for (i in 0 until 4) { o.straight[i] += straight[i]; o.left[i] += left[i]; o.right[i] += right[i] }
            o.straightMs += straightMs
        }
    }

    private val bins = Bins()
    private var pending: Bins? = null

    private var lowStart = -1L
    private var lowCounted = false
    private var lowSegments = 0
    private var lowMs = 0L
    private var distanceM = 0.0
    private var maxKmh = 0.0
    private var missedMs = 0L
    private var fastM = 0.0
    private var fastMs = 0L

    fun onStep(s: SpeedStep, events: List<WheelEvent>, det: FaultDetector) {
        frames++
        if (firstT < 0) firstT = s.tMs
        if (lastT >= 0) {
            val gap = s.gapMs
            if (gap > 100) gaps++
            longestGap = max(longestGap, gap)
            if (s.reset && gap > PAUSE_MS) missedMs += gap
        }
        if (s.reset && frames > 1) resets++
        lastT = s.tMs
        s.bridge?.let { b -> if (b.ms > PAUSE_MS) missedMs -= b.ms }
        ways(s, det)
        rings.onStep(s)

        for (e in events) when (e.type) {
            EventType.LATCHED_AT_START -> { atStart += e.wheel; latchedMs[e.wheel] += s.tMs - e.tMs }
            EventType.FAULT_ONSET -> {
                faults += FaultSummary(e.wheel, e.wallMs, e.speedKmh, e.ratioBefore, null, null, since(e))
                latchedMs[e.wheel] += s.tMs - e.tMs // the confirmation time, from the first frozen frame
                episodeLatchedMs[e.wheel] = s.tMs - e.tMs
                pending = null // the held-back frames were the start of the fault
            }
            EventType.STALL -> stalls[e.wheel]++
            EventType.DEVIATION -> deviations++
            EventType.RESUMED -> {
                val i = faults.indexOfLast { it.wheel == e.wheel && it.latchedS == null }
                if (i >= 0) faults[i] = faults[i].copy(latchedS = episodeLatchedMs[e.wheel] / 1000.0, afterClear = e.afterClear)
                // A counter that comes back means that the fault was cleared, by this app or by the ignition.
                if (ways[e.wheel]?.clear != true) ways[e.wheel] = Way(true, s.tMs)
            }
        }
        if (pending != null && !det.anyPending()) {
            pending!!.addTo(bins) // the episode was a stall: keep its frames
            pending = null
        }
        // Latched time counts only while frames come in: a long gap (joined log segments, an
        // ignition cycle, a lost link) is not time we saw the counter frozen.
        if (!s.reset) for (i in 0 until 4) if (det.latched(i)) { latchedMs[i] += s.gapMs; episodeLatchedMs[i] += s.gapMs }

        val d = s.deltas
        if (d != null) {
            val m = front(d)
            distanceM += m
            if (s.speeds != null && (s.speeds[FL] + s.speeds[FR]) / 2 >= DriveReport.FAST_KMH) { fastM += m; fastMs += s.gapMs }
            val target = when {
                det.anyLatched() -> null
                det.anyPending() -> pending ?: Bins().also { pending = it }
                else -> bins
            }
            val ls = s.longSpeeds
            if (target != null && s.counted.all { it } && ls != null && (ls[FL] + ls[FR]) / 2 >= minClassifyKmh && ls[FR] > 0) {
                val r = ls[FL] / ls[FR]
                val bin = when {
                    r < 1 - straightTolerance -> target.left
                    r > 1 + straightTolerance -> target.right
                    else -> { target.straightMs += s.gapMs; target.straight }
                }
                for (i in 0 until 4) bin[i] += d[i].toLong()
            }
        }

        // The speed before and after a short break is about the same.
        s.bridge?.let { b -> front(b.pulses).let { m -> distanceM += m; if (m / b.ms * 3600 >= DriveReport.FAST_KMH) { fastM += m; fastMs += b.ms } } }

        s.speeds?.let { sp ->
            val healthy = (0 until 4).filter { !det.latched(it) }
            val avg = if (healthy.isEmpty()) 0.0 else healthy.map { sp[it] }.average()
            // The car's speed, not one wheel's, and over 2 s: frames arrive unevenly, which exaggerates a short window.
            s.longSpeeds?.let { l -> if (healthy.isNotEmpty()) maxKmh = max(maxKmh, healthy.map { l[it] }.average()) }
            if (avg > 0.5 && avg < lowSpeedKmh) {
                if (lowStart < 0) { lowStart = s.tMs; lowCounted = false }
                if (!lowCounted && s.tMs - lowStart >= 1000) { lowSegments++; lowCounted = true }
                lowMs += s.gapMs
            } else {
                lowStart = -1
            }
        }
    }

    private fun front(pulses: IntArray) = (calc.metres(pulses[FL].toLong(), FL) + calc.metres(pulses[FR].toLong(), FR)) / 2

    private fun ways(s: SpeedStep, det: FaultDetector) {
        val cleared = det.lastClearMs
        if (cleared != seenClear || ways[0] == null) {
            // Cleared a while before the recording began: how far the car went since then, nobody knows.
            val fresh = cleared <= s.tMs && s.tMs - cleared < RECENT_MS && cleared != seenClear
            for (w in 0 until 4) if (fresh || ways[w] == null) ways[w] = Way(fresh, if (fresh) cleared else s.tMs).also { if (fresh) it.openMs = s.tMs - cleared }
            seenClear = cleared
        }
        for (w in 0 until 4) {
            val way = ways[w]!!
            s.deltas?.let { way.pulses += it[w].toLong() }
            // A wheel also turns uncounted until the module lets it count again, up to a second after the clear.
            if ((s.reset || !s.counted[w]) && way.fromMs < s.tMs - s.gapMs) way.openMs += s.gapMs
            s.bridge?.takeIf { it.pulses[w] > 0 && it.ms <= way.openMs }?.let { way.pulses += it.pulses[w].toLong(); way.openMs -= it.ms }
            if (way.openMs > 0 && s.speeds != null && s.speeds[w] > 0) {
                // The speed after a few seconds says how far it was. After minutes it says nothing.
                if (way.openMs <= GUESS_MS) way.estimatedTurns += s.speeds[w] / 3.6 * way.openMs / 1000 / calc.circumferenceM else way.unseenMs += way.openMs
                way.openMs = 0
            }
        }
    }

    private fun since(e: WheelEvent): Since? = ways[e.wheel]?.let { w ->
        val turns = calc.turns(w.pulses, e.wheel) + w.estimatedTurns
        Since(w.clear, (e.tMs - w.fromMs).coerceAtLeast(0) / 1000.0, turns, w.estimatedTurns, turns * calc.circumferenceM / 1000, w.unseenMs / 1000.0)
    }

    fun build(): DriveReport {
        val dur = if (firstT >= 0) (lastT - firstT) / 1000.0 else 0.0
        fun ratio(a: Long, b: Long) = if (a + b >= 200 && b > 0) a.toDouble() / b else null
        return DriveReport(
            startWallMs = startWallMs,
            durationS = dur,
            frames = frames,
            framesPerS = (dur - missedMs / 1000.0).let { if (it > 0) frames / it else 0.0 }, // the breaks left out
            windows = windows,
            gaps = gaps,
            longestGapMs = longestGap,
            resets = resets,
            faults = faults.toList(),
            latchedS = DoubleArray(4) { latchedMs[it] / 1000.0 },
            stalls = stalls.copyOf(),
            deviations = deviations,
            straightS = bins.straightMs / 1000.0,
            rlRrStraight = ratio(bins.straight[RL], bins.straight[RR]),
            flFrStraight = ratio(bins.straight[FL], bins.straight[FR]),
            rlRrLeft = ratio(bins.left[RL], bins.left[RR]),
            rlRrRight = ratio(bins.right[RL], bins.right[RR]),
            lowSpeedSegments = lowSegments,
            lowSpeedS = lowMs / 1000.0,
            distanceKm = distanceM / 1000,
            maxKmh = maxKmh,
            circumferenceM = calc.circumferenceM,
            missedS = missedMs / 1000.0,
            fastKm = fastM / 1000,
            fastS = fastMs / 1000.0,
            latchedAtStart = atStart.toList(),
            rings = rings.result(),
        )
    }

    private companion object {
        /** Longer without a frame is time that was not recorded, unless its pulses are known afterwards. */
        const val PAUSE_MS = 600L

        const val GUESS_MS = 10_000L

        /** A code clear this long before the first frame still belongs to the recording. */
        const val RECENT_MS = 60_000L
    }
}

/**
 * Circumference calibration: the new value scales the old one by reference ÷ measured speed.
 * The front wheels are used because on this rear-wheel-drive car they do not slip under power.
 */
object Calibration {
    fun newCircumference(currentM: Double, measuredFrontKmh: Double, referenceKmh: Double): Double? {
        if (measuredFrontKmh < 15 || referenceKmh < 15) return null
        val c = currentM * referenceKmh / measuredFrontKmh
        return c.takeIf { it in 1.5..2.6 } // plausible for car tyres
    }
}
