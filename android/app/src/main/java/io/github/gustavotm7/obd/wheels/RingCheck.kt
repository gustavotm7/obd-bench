package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.vehicles.WheelConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** What the signal of one wheel does over a turn of it. */
class RingProfile(
    val wheel: Int,
    /** How far the wheel turned while it was measured. */
    val turns: Double,
    /** Strength of the rhythm of exactly once per turn, in pulses, and of the others nearby (95 % are weaker). */
    val once: Double,
    val background: Double,
    /** Once per turn on the wheel at the other side of the axle. */
    private val otherSide: Double,
    /** Pulses more or less than the other wheels let expect, tooth by tooth over one turn. */
    val teeth: DoubleArray,
    private val pulsesPerTooth: Int = 2,
    private val toothSpacingMm: Double? = null,
) {
    enum class Shape {
        /** Not far enough yet. */
        UNKNOWN,
        /** Flat: a healthy ring. */
        FLAT,
        /** One sharp step per turn: one gap that is too wide, as in a cracked ring. */
        STEP,
        /** A smooth wave: ring or hub off centre. */
        WAVE,
    }

    /** The biggest step from two teeth to the next two, with its sign. */
    val step: Double = teeth.indices.map { tooth(it) + tooth(it + 1) - tooth(it - 1) - tooth(it - 2) }.maxByOrNull { abs(it) }?.div(2) ?: 0.0

    /**
     * What lies closer to all the teeth: a saw tooth (one step, then slowly back) or a sine, each at its best place and
     * height? True if the sine leaves [times] as much unexplained. The biggest step alone does not tell: on a short
     * drive a few teeth stand out by chance.
     */
    private fun sawBefore(times: Double): Boolean {
        val n = teeth.size
        val mean = teeth.average()
        val c = (0 until n).sumOf { (teeth[it] - mean) * cos(2 * PI * it / n) }
        val s = (0 until n).sumOf { (teeth[it] - mean) * sin(2 * PI * it / n) }
        // How much of the teeth each of them explains, as a sum of squares.
        val sine = 2.0 / n * (c * c + s * s)
        val slope = DoubleArray(n) { it - (n - 1) / 2.0 }
        val saw = (0 until n).maxOf { from -> (0 until n).sumOf { (tooth(from + it) - mean) * slope[it] }.let { it * it } } / slope.sumOf { it * it }
        val all = teeth.sumOf { (it - mean) * (it - mean) }
        return all - sine > times * (all - saw)
    }

    private fun tooth(i: Int) = teeth[(i + teeth.size) % teeth.size]

    val shape: Shape = run {
        val clear = once >= 0.1 && once >= 3 * background && once >= 3 * otherSide
        when {
            // On a short drive the crack must stand out clearly from a wave as well.
            clear && turns >= SURE_TURNS && sawBefore(if (turns < FLAT_TURNS) 1.5 else 1.0) -> Shape.STEP
            turns < FLAT_TURNS -> Shape.UNKNOWN
            clear -> Shape.WAVE
            else -> Shape.FLAT
        }
    }

    val bad: Boolean get() = shape == Shape.STEP || shape == Shape.WAVE

    /** How much wider the wide space between two teeth is than the others. Approximate: [GAP_ERROR_MM] either way. */
    val extraGapMm: Double? get() = if (shape == Shape.STEP && toothSpacingMm != null) abs(step) / pulsesPerTooth * toothSpacingMm else null

    companion object {
        /** A crack shows in 200 m. To call a ring healthy, or off centre, takes 600 m: over less, chance looks like a weak wave. */
        const val SURE_TURNS = 100.0
        const val FLAT_TURNS = 300.0
        const val GAP_ERROR_MM = 0.5
    }
}

/**
 * Is the tone ring of a wheel whole? Its pulses, minus those that the wheels of the other axle let expect, are laid
 * over one turn of the wheel, tooth by tooth. A ring with one gap too wide makes one sharp step in each turn, one
 * off centre a smooth wave, a healthy one nothing. It needs no fault and no special drive: some hundred metres
 * above 30 km/h do. (The pulses must be counted right: a counter unwrapped with 256 instead of 255 steps adds one at
 * every wrap. That moves the place on the ring, and the step smears away.)
 *
 * It measures the spacing of the teeth, not the air gap to the sensor: on the car it stayed the same with a spacer
 * under the sensor and without.
 *
 * On the 2014 Genesis Coupe with the suspected cracked ring, in every drive: rear left 0.35 pulses once per turn with
 * a step of 0.8 to 1.0, all other wheels below 0.06 and 0.2.
 */
class RingCheck(private val cfg: WheelConfig) {
    private val pulsesPerRev = cfg.pulsesPerRev

    private class Sums(teeth: Int) {
        val re = DoubleArray(FIFTIETHS.size)
        val im = DoubleArray(FIFTIETHS.size)
        val fold = DoubleArray(teeth * 2)
        val hits = IntArray(teeth * 2)
        var n = 0
    }

    /** Wheel [w], measured against [others]. */
    private inner class Wheel(val w: Int, val others: List<Int>) {
        private val perTurn = pulsesPerRev[w]
        private val x = ArrayList<Double>() // turns
        private val y = ArrayList<Double>() // pulses more than expected
        private var pulses = 0L
        /** All the angles there are: a pulse moves the rhythm of n / 50 per turn on by n steps. A long log needs hundreds of millions. */
        private val sines = DoubleArray(50 * perTurn) { sin(2 * PI * it / (50 * perTurn)) }
        private val cosines = DoubleArray(50 * perTurn) { cos(2 * PI * it / (50 * perTurn)) }
        private var expected = 0.0
        private var from = 0.0
        private var sums = Sums(perTurn / 2)

        // The finished stretches.
        private val strength = DoubleArray(FIFTIETHS.size)
        private val fold = DoubleArray(perTurn)
        private val hits = IntArray(perTurn)
        private var points = 0
        var turns = 0.0
            private set

        fun add(d: IntArray) {
            pulses += d[w].toLong()
            expected += others.sumOf { d[it].toDouble() * perTurn / pulsesPerRev[it] } / others.size
            x += pulses.toDouble() / perTurn
            y += pulses - expected
            if (x.last() - x.first() >= BLOCK_TURNS) block()
        }

        /** Takes the slow trend (tyres, bends, slip) out of a block: a parabola. The rest goes into the sums. */
        private fun block() {
            if (x.size >= MIN_POINTS) {
                val x0 = (x.first() + x.last()) / 2
                val s = DoubleArray(5)
                val v = DoubleArray(3)
                for (i in x.indices) {
                    var p = 1.0
                    for (e in 0 until 5) { s[e] += p; if (e < 3) v[e] += p * y[i]; p *= x[i] - x0 }
                }
                solve(s, v)?.let { (a, b, c) ->
                    for (i in x.indices) {
                        val u = x[i] - x0
                        val r = y[i] - (a + b * u + c * u * u)
                        val pulse = (x[i] * perTurn).roundToLong()
                        for (o in FIFTIETHS.indices) {
                            val phi = (pulse * FIFTIETHS[o] % sines.size).toInt()
                            sums.re[o] += r * cosines[phi]
                            sums.im[o] += r * sines[phi]
                        }
                        val at = (pulse % perTurn).toInt()
                        sums.fold[at] += r
                        sums.hits[at]++
                    }
                    sums.n += x.size
                    turns += x.last() - x.first()
                }
            }
            x.clear()
            y.clear()
        }

        /** After a break the wheel may stand anywhere: its rhythm begins anew. */
        fun end() {
            x.clear(); y.clear()
            if (sums.n >= MIN_STRETCH) add(strength, fold, hits)
            if (sums.n > 0) { points += if (sums.n >= MIN_STRETCH) sums.n else 0; sums = Sums(perTurn / 2) }
        }

        /** Adds the current stretch, turned so that its rhythm of once per turn begins where that of the others does. */
        private fun add(strength: DoubleArray, fold: DoubleArray, hits: IntArray) {
            for (o in FIFTIETHS.indices) strength[o] += 2 * hypot(sums.re[o], sums.im[o])
            val by = (atan2(sums.im[0], sums.re[0]) / (2 * PI) * perTurn).roundToInt()
            for (i in 0 until perTurn) {
                val to = ((i - by) % perTurn + perTurn) % perTurn
                fold[to] += sums.fold[i]
                hits[to] += sums.hits[i]
            }
        }

        /** Strengths of the rhythms, and the pulses at each tooth. */
        fun measured(): Pair<DoubleArray, DoubleArray>? {
            val s = strength.copyOf()
            val f = fold.copyOf()
            val h = hits.copyOf()
            var n = points
            if (sums.n >= MIN_STRETCH) { add(s, f, h); n += sums.n }
            if (n == 0) return null
            return DoubleArray(s.size) { s[it] / n } to DoubleArray(perTurn / 2) { t -> (h[2 * t] + h[2 * t + 1]).let { c -> if (c == 0) 0.0 else (f[2 * t] + f[2 * t + 1]) / c } }
        }
    }

    // The rear wheels against both front ones. The front ones against the rear right only: they turn alike, and so
    // could not be told from each other.
    private val wheels = listOf(Wheel(FL, listOf(RR)), Wheel(FR, listOf(RR)), Wheel(RL, listOf(FL, FR)), Wheel(RR, listOf(FL, FR)))

    fun onStep(s: SpeedStep) {
        val d = s.deltas
        val v = s.longSpeeds
        // Slowly the pulses are too coarse in time, and a car that parks turns too sharply.
        if (d == null || v == null || v[RR] < MIN_KMH || s.counted.any { !it }) wheels.forEach { it.end() } else wheels.forEach { it.add(d) }
    }

    /** One profile per wheel (FL, FR, RL, RR), or null while nothing could be measured. */
    fun result(): List<RingProfile>? {
        val m = wheels.map { it.measured() ?: return null }
        return wheels.map { w ->
            val (s, teeth) = m[w.w]
            val near = s.drop(1).sorted()
            RingProfile(w.w, w.turns, s[0], near[near.size * 95 / 100], m[w.w xor 1].first[0], teeth, cfg.pulsesPerTooth, cfg.rearToothSpacingMm.takeIf { w.w >= RL })
        }
    }

    private companion object {
        const val MIN_KMH = 30.0
        const val BLOCK_TURNS = 12.0
        const val MIN_POINTS = 12
        const val MIN_STRETCH = 60

        /** The rhythms, in fiftieths per turn: once per turn, then the others to compare with. */
        val FIFTIETHS: IntArray = intArrayOf(50) + (30..70).filter { abs(it - 50) > 3 }

        /** Normal equations of a parabola: [s] sums of powers, [v] of the values. */
        fun solve(s: DoubleArray, v: DoubleArray): Triple<Double, Double, Double>? {
            val m = Array(3) { r -> DoubleArray(4) { c -> if (c < 3) s[r + c] else v[r] } }
            for (c in 0 until 3) {
                val p = (c until 3).maxBy { abs(m[it][c]) }
                if (abs(m[p][c]) < 1e-9) return null
                m[c] = m[p].also { m[p] = m[c] }
                for (r in 0 until 3) if (r != c) { val f = m[r][c] / m[c][c]; for (q in c until 4) m[r][q] -= f * m[c][q] }
            }
            return Triple(m[0][3] / m[0][0], m[1][3] / m[1][1], m[2][3] / m[2][2])
        }
    }
}
