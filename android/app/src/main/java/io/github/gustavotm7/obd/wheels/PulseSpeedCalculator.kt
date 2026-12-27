package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.vehicles.WheelConfig
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Wheel order used everywhere: FL, FR, RL, RR. */

val WHEELS = listOf("FL", "FR", "RL", "RR")
const val FL = 0
const val FR = 1
const val RL = 2
const val RR = 3

/** What happened in a break, known a few frames after it. */
class Bridge(val pulses: IntArray, val ms: Long)

/** Result of feeding one wheel-counter frame into [PulseSpeedCalculator]. */
class SpeedStep(
    /** When the frame arrived. */
    val tMs: Long,
    /** The counters as they are in the frame. */
    val counts: IntArray,
    /** Wheels whose counter says "invalid" instead of a number. */
    val invalid: BooleanArray,
    /** Wheels with a valid counter in this frame and the one before: only their [deltas] say something. */
    val counted: BooleanArray,
    /**
     * Pulses since the previous frame, 0 for a wheel that was not valid in both. Null for the first frame
     * and after a break; what happened in it may follow as [bridge] of a later step.
     */
    val deltas: IntArray?,
    /** km/h over the last 0.5 s, or null until there is that much. 0 for a wheel without a valid counter. */
    val speeds: DoubleArray?,
    /** Pulses per wheel in that 0.5 s. */
    val windowPulses: LongArray?,
    /** km/h over the last 2 s (at least 0.8 s of it); steadier, for straight or turn, and the deviation. */
    val longSpeeds: DoubleArray?,
    /** Time since the previous frame by the car's clock; after a break all that no frame accounts for. 0 for the first. */
    val gapMs: Long,
    val reset: Boolean,
    val bridge: Bridge? = null,
)

/**
 * Turns the wheel pulse counters into pulses and speeds.
 *
 * **Time.** Frames arrive in bursts, up to a second late, so their arrival says little about speed. The car
 * sends one every 20 ms: speed = pulses per frame × 50 ÷ pulses per turn × circumference. When frames are
 * missing, the pulses tell how many (at 27 per frame, a step of 81 is three frames). In long gaps that is
 * ambiguous, because the counters begin again after 255. There the clock helps: when the app starts to
 * listen anew, the adapter has nothing left to send, so that frame is punctual ([windowStarts]). A frame that
 * is late in between, up to a second, is followed by those that were held up with it: nothing is missing.
 *
 * **Breaks.** For more than [BREAK_MS] without a frame the speed may have changed too much to tell at once.
 * It is known 0.1 s later, from the speeds before and after ([SpeedStep.bridge]). Beyond [BRIDGE_MS] the
 * pulses are lost.
 */
class PulseSpeedCalculator(val cfg: WheelConfig, circumferenceM: Double) {
    @Volatile var circumferenceM: Double = circumferenceM
    private val pulsesPerRev = cfg.pulsesPerRev
    private val steps = cfg.counterSteps
    private val period = cfg.framePeriodMs.toDouble()

    /** [k]: frame periods so far. [alive]: those in which the wheel had a valid counter. */
    private class Snap(val k: Long, val totals: LongArray, val alive: LongArray)

    /** The counters' steps from one frame to the next, as they came. */
    private class Step(val pulses: IntArray, val valid: BooleanArray)

    private class Break(val pulses: IntArray, val valid: BooleanArray, val periods: Int, val ms: Long, val before: DoubleArray?)

    private var prevCounts: IntArray? = null
    private var prevT = 0L
    private var k = 0L
    /** When frame 0 would have arrived without delay. */
    private var base = 0.0
    private val totals = LongArray(4)
    private val alive = LongArray(4)
    private val ring = ArrayDeque<Snap>()
    private val recent = ArrayDeque<Step>()
    private var open: Break? = null
    private var starts = true
    private var told = false

    /**
     * The next frame is the first one after the adapter was told to listen again. For a source that never says
     * so (an old recording), a pause between two frames counts as one.
     */
    fun windowStarts() { starts = true; told = true }

    fun reset() {
        prevCounts = null
        ring.clear()
        recent.clear()
        open = null
        starts = true
    }

    private fun valid(counts: IntArray, i: Int) = counts[i] != cfg.invalidValue

    fun onFrame(tMs: Long, counts: IntArray): SpeedStep {
        val invalid = BooleanArray(4) { !valid(counts, it) }
        val prev = prevCounts
        val gap = if (prev == null) 0 else tMs - prevT
        val first = starts || (!told && gap > IN_WINDOW_MS)
        starts = false
        prevCounts = counts.copyOf()
        prevT = tMs
        if (prev == null || gap < 0) {
            begin(tMs)
            return SpeedStep(tMs, counts.copyOf(), invalid, BooleanArray(4), null, null, null, null, 0, true)
        }
        val both = BooleanArray(4) { valid(prev, it) && !invalid[it] }
        val d = IntArray(4) { if (both[it]) (counts[it] - prev[it] + steps) % steps else 0 }
        val rate = rates()
        if (!first && both.any { it }) { recent.addLast(Step(d.copyOf(), both)); if (recent.size > RECENT) recent.removeFirst() }
        // Time that no counted frame accounts for. After the phone has slept, the frames of long ago arrive first, one
        // right behind the other, and only then those of now: the time that is lost is not the time between two of them.
        val lost = max(gap, (tMs - base - k * period).roundToLong())
        // 0: nothing fits, so guess nothing.
        val n = if (first && (gap > (if (rate == null) IN_WINDOW_MS else BREAK_MS) || lost > BRIDGE_MS)) 0 else periods(tMs, d, both, rate, first)
        if (n == 0) {
            val by = max(1, ((tMs - base) / period - k).roundToInt())
            open = if (lost <= BRIDGE_MS) Break(d, both, by, lost, rate) else null
            begin(tMs)
            return SpeedStep(tMs, counts.copyOf(), invalid, both, null, null, null, null, lost, true)
        }
        k += n
        val late = tMs - base - k * period
        // No frame comes before it was sent: the clock goes by the earliest one, unless a period too many was
        // counted just now. And the clocks of car and phone drift apart a little.
        base += if (late < 0) late * (if (n == 1) 1.0 else 0.3) else if (first && late < 60) late * 0.02 else 0.0
        for (i in 0 until 4) if (both[i]) {
            rate?.let { d[i] += wraps(n * it[i], d[i]) }
            totals[i] += d[i].toLong()
            alive[i] += n.toLong()
        }
        if (rate == null) ring.clear() // how many frames that were is not known yet
        ring.addLast(Snap(k, totals.copyOf(), alive.copyOf()))
        while (ring.size > 2 && k - ring[1].k >= LONG) ring.removeFirst()
        val (speeds, pulses) = window(SHORT, SHORT)
        return SpeedStep(tMs, counts.copyOf(), invalid, both, d, speeds, pulses, window(LONG, LONG * 2 / 5).first, (n * period).toLong(), false, bridge())
    }

    private fun begin(tMs: Long) {
        k = 0
        base = tMs.toDouble()
        recent.clear()
        ring.clear()
        ring.addLast(Snap(0, totals.copyOf(), alive.copyOf()))
    }

    /** Whole turns of the counter to add to [d] to come close to [expected]. */
    private fun wraps(expected: Double, d: Int): Int = max(0, ((expected - d) / steps).roundToInt()) * steps

    /**
     * Pulses per frame of each wheel, or null while too little is known. Most frames follow the one before, so the
     * usual step is that of one frame. It is taken from the steps as they came, not from what was made of them:
     * a wrong idea would confirm itself. A wheel without its own counts takes the others'.
     */
    private fun rates(): DoubleArray? {
        if (recent.size < KNOWN) return null
        fun size(d: Step) = (0 until 4).filter { d.valid[it] }.map { d.pulses[it].toDouble() / pulsesPerRev[it] }.average()
        val usual = recent.map(::size).sorted()[recent.size / 2]
        val single = recent.filter { abs(size(it) - usual) <= 0.3 * usual + 0.02 }
        val own = DoubleArray(4) { i -> single.filter { it.valid[i] }.let { l -> if (l.isEmpty()) Double.NaN else l.sumOf { it.pulses[i] }.toDouble() / l.size } }
        val turns = own.indices.filter { !own[it].isNaN() }.map { own[it] / pulsesPerRev[it] }
        if (turns.isEmpty()) return null
        return DoubleArray(4) { if (own[it].isNaN()) turns.average() * pulsesPerRev[it] else own[it] }
    }

    /** How many frame periods lie between the last frame and this one: what suits the pulses and the clock best. 0 if nothing does. */
    private fun periods(tMs: Long, d: IntArray, both: BooleanArray, rate: DoubleArray?, first: Boolean): Int {
        val late = tMs - base - k * period // if it were the last frame again
        val c = late / period
        if (rate == null) return 1 // the pulses mean nothing yet
        val to = if (first) max(1, c.toInt()) + 9 else 7
        val used = (0 until 4).filter { both[it] }
        val moving = (0 until 4).all { !both[it] || rate[it] >= 1.5 }
        var best = 1
        var least = Double.MAX_VALUE
        for (n in 1..to) {
            var cost = 0.0
            if (moving) {
                val each = used.map { i ->
                    val want = n * rate[i]
                    val off = ((d[i] - want) % steps + 1.5 * steps) % steps - steps / 2.0
                    // The more frames, the more the speed may have changed.
                    (off / (0.8 + 0.012 * want + 0.02 * n.toDouble().pow(1.5))).pow(2)
                }.sorted()
                // One wheel may have a fault of its own: three that agree are right.
                cost = each.take(3).average()
            }
            val left = late - n * period
            // The clock may have been set by a late frame: then the pulses have the last word.
            cost += min(if (first) (left / (if (left > 0) 35.0 else 12.0)).pow(2) else n - 1.0 + if (n > 1 && left < 0) (left / 25).pow(2) else 0.0, NO_FIT - 5)
            if (cost < least) { least = cost; best = n }
        }
        return if (least < NO_FIT) best else 0
    }

    /** The pulses of the last break, as soon as the speed after it is known. */
    private fun bridge(): Bridge? {
        val b = open ?: return null
        val after = rates() ?: return null
        open = null
        val mean = DoubleArray(4) { i -> b.before?.let { (it[i] + after[i]) / 2 } ?: after[i] }
        fun off(n: Int, i: Int) = (n * mean[i] - b.pulses[i]).let { it - (it / steps).roundToLong() * steps }
        val used = (0 until 4).filter { b.valid[it] }
        val n = (max(1, b.periods - 1)..b.periods + 1).minBy { n -> used.sumOf { off(n, it).pow(2) } + abs(n - b.periods) }
        return Bridge(IntArray(4) { if (b.valid[it]) b.pulses[it] + wraps(n * mean[it], b.pulses[it]) else 0 }, b.ms)
    }

    /** Speeds and pulses over the last [w] periods; null until there are [least] of them. */
    private fun window(w: Int, least: Int): Pair<DoubleArray?, LongArray?> {
        val now = ring.last()
        // The last snapshot that is far enough back: one frame more than asked for is better than less.
        val from = ring.lastOrNull { now.k - it.k >= w } ?: ring.first()
        if (now.k - from.k < least) return null to null
        val pulses = LongArray(4) { now.totals[it] - from.totals[it] }
        return DoubleArray(4) { i -> (now.alive[i] - from.alive[i]).let { if (it == 0L) 0.0 else kmh(pulses[i], (it * period).toLong(), i) } } to pulses
    }

    fun kmh(pulses: Long, dtMs: Long, wheel: Int): Double =
        if (dtMs <= 0) 0.0 else pulses * 1000.0 / dtMs / pulsesPerRev[wheel] * circumferenceM * 3.6

    fun turns(pulses: Long, wheel: Int): Double = pulses.toDouble() / pulsesPerRev[wheel]

    /** Metres travelled for [pulses] on [wheel]. */
    fun metres(pulses: Long, wheel: Int): Double = turns(pulses, wheel) * circumferenceM

    private companion object {
        /** In frame periods: the speed is that of the last 0.5 s, the steady one of 2 s. */
        const val SHORT = 25
        const val LONG = 100

        /** So many steps must be known before the pulses can tell anything, and the rate is that of the last so many. */
        const val KNOWN = 5
        const val RECENT = 15

        /** Within a window frames follow each other faster than this. */
        const val IN_WINDOW_MS = 85
        const val BREAK_MS = 300

        /** Pulses and clock that are this far off (six times what is usual) fit no number of frames. */
        const val NO_FIT = 40.0
        const val BRIDGE_MS = 2_500
    }
}
