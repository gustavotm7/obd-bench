package io.github.gustavotm7.obd.wheels

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Experimental: does a rear wheel's signal repeat with each of its own turns?
 *
 * The pulses of the wheel minus those that the front wheels let expect wander by less than a pulse. What turns
 * with the wheel shows in them as a rhythm of exactly once per turn: a tone ring that is cracked or not centred.
 * A bad cable or connector has no such rhythm. To see that it is no accident, it is measured against other
 * rhythms nearby (0.6 to 1.4 times per turn) and against the wheel on the other side.
 *
 * On the 2014 Genesis Coupe with the suspected cracked ring: rear left 0.35 pulses, rear right 0.02, others up to 0.05,
 * in every drive, from 45 km/h on, also in one without any fault.
 */
class OncePerTurn(private val pulsesPerRev: List<Int>) {
    /** Pulses, except [turns]. [others]: 95 % of the other rhythms of the rear left wheel are weaker. */
    class Result(val rl: Double, val rr: Double, val others: Double, val turns: Double, private val twice: Double, private val thrice: Double) {
        val enough: Boolean get() = turns >= MIN_TURNS

        /** The rear left signal clearly repeats with its turns. */
        val clear: Boolean get() = enough && rl >= 0.12 && rl >= 3 * others && rl >= 3 * rr

        /** A smooth wave is a ring off centre. With twice and three times per turn in it, it is a jump at one spot. */
        val atOneSpot: Boolean get() = clear && twice >= 0.35 * rl && thrice >= 0.2 * rl

        /** Height of that jump: a sawtooth is π times as high as its first harmonic. */
        val jump: Double get() = PI * rl
    }

    private class Sums { val re = DoubleArray(ORDERS.size); val im = DoubleArray(ORDERS.size); var n = 0 }

    /** One wheel in the current stretch without a break. */
    private inner class Wheel(val w: Int) {
        val x = ArrayList<Double>() // turns
        val y = ArrayList<Double>() // pulses more than expected
        var pulses = 0L
        var front = 0L
        var sums = Sums()
        val total = DoubleArray(ORDERS.size) // amplitude × points of the finished stretches
        var points = 0

        fun add(d: IntArray) {
            pulses += d[w].toLong()
            front += (d[FL] + d[FR]).toLong()
            x += pulses.toDouble() / pulsesPerRev[w]
            y += pulses - front / 2.0 * pulsesPerRev[w] / pulsesPerRev[FL]
            if (x.last() - x.first() >= BLOCK_TURNS) block()
        }

        /** Takes the slow trend (tyres, turns, slip) out of a block: a parabola. The rest goes into the sums. */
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
                        for (o in ORDERS.indices) {
                            val phi = 2 * PI * ORDERS[o] * x[i]
                            sums.re[o] += r * cos(phi)
                            sums.im[o] += r * sin(phi)
                        }
                    }
                    sums.n += x.size
                }
            }
            x.clear()
            y.clear()
        }

        /** After a break the wheel may stand anywhere: its rhythm begins anew, only its strength counts on. */
        fun end() {
            if (sums.n >= MIN_STRETCH) {
                for (o in ORDERS.indices) total[o] += 2 * hypot(sums.re[o], sums.im[o])
                points += sums.n
            }
            sums = Sums()
            x.clear(); y.clear()
        }

        fun strength(): DoubleArray? {
            val open = sums.n >= MIN_STRETCH
            val n = points + if (open) sums.n else 0
            return if (n == 0) null else DoubleArray(ORDERS.size) { o -> (total[o] + if (open) 2 * hypot(sums.re[o], sums.im[o]) else 0.0) / n }
        }
    }

    private val rl = Wheel(RL)
    private val rr = Wheel(RR)
    private var turns = 0.0

    fun onStep(s: SpeedStep) {
        val d = s.deltas
        val v = s.longSpeeds
        // Slowly the pulses are too coarse in time, and a car that parks turns too sharply.
        if (d == null || v == null || v[RR] < MIN_KMH || s.counted.any { !it }) return end()
        rl.add(d)
        rr.add(d)
        turns += d[RL].toDouble() / pulsesPerRev[RL]
    }

    private fun end() { rl.end(); rr.end() }

    fun result(): Result? {
        val l = rl.strength() ?: return null
        val r = rr.strength() ?: return null
        val near = ORDERS.indices.filter { it >= FIRST_OTHER }.map { l[it] }.sorted()
        return Result(l[0], r[0], near[(near.size * 95) / 100], turns, l[1], l[2])
    }

    companion object {
        /** Fewer turns than this can look like anything: 200 m. */
        const val MIN_TURNS = 100.0
        private const val MIN_KMH = 30.0
        private const val BLOCK_TURNS = 12.0
        private const val MIN_POINTS = 12
        private const val MIN_STRETCH = 60
        private const val FIRST_OTHER = 3

        /** Once, twice and three times per turn, then the others to compare with. */
        private val ORDERS: DoubleArray = doubleArrayOf(1.0, 2.0, 3.0) + (30..70).map { it / 50.0 }.filter { abs(it - 1) > 0.07 }

        /** Normal equations of a parabola: [s] sums of powers, [v] of the values. */
        private fun solve(s: DoubleArray, v: DoubleArray): Triple<Double, Double, Double>? {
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
