package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real drives in /testdata, by name. */
object Recorded {
    private val dir by lazy { generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "testdata/fixtures") }.first { it.exists() } }

    fun text(name: String): String = File(dir, name).let { f -> if (f.extension == "gz") GZIPInputStream(f.inputStream()).use { it.readBytes().decodeToString() } else f.readText() }

    fun analyse(name: String, clears: List<Long>? = null): LogAnalysisResult {
        val t = text(name)
        return LogAnalysis.analyse(LogReader.readFrames(t), Vehicles.GenesisBK2.wheels!!, 2.0, clears ?: LogReader.readClears(t, "7D1"))
    }
}

/**
 * Two drives of 22 December 2026 with the suspected cracked ring at the rear left. The numbers are those of
 * testdata/analyze_4b1.py, which follows the same rules in its own way.
 */
class Dec22Test {
    private fun near(want: List<Double>, got: List<Double>, by: Double) {
        assertEquals("$got", want.size, got.size)
        want.zip(got).forEach { (w, g) -> assertEquals("$got", w, g, by) }
    }

    @Test fun afternoon() {
        val a = Recorded.analyse("genesis_20261222_123527.csv.gz")
        val r = a.report
        println(r.toText())
        assertEquals(17381, r.frames)
        near(listOf(96.6, 106.6), r.faults.map { it.speedKmh!! }, 1.0)
        assertTrue(r.faults.all { it.wheel == RL && it.ratioBefore!! in 0.995..1.005 })
        assertEquals(emptyList<Int>(), r.latchedAtStart)
        assertEquals(0.999, r.rlRrStraight!!, 0.001)
        assertEquals(0, r.stalls.sum() + r.deviations)
        assertEquals("not 158, as from the arrival times", 113.7, r.maxKmh, 1.5)
        assertNull("two faults make no pattern", r.sameTurns())
    }

    @Test fun night() {
        val a = Recorded.analyse("genesis_20261222_232630.csv.gz")
        val r = a.report
        println(r.toText())
        println(r.sameTurns())
        println(r.rhythm())
        assertEquals(68304, r.frames)
        // Invalid from the first frame on: an old fault. Then six new ones, each until the codes were cleared.
        assertEquals(listOf(RL), r.latchedAtStart)
        assertEquals(1, a.events.count { it.type == EventType.LATCHED_AT_START })
        near(listOf(115.8, 116.0, 115.8, 116.1, 66.3, 68.3), r.faults.map { it.speedKmh!! }, 1.0)
        assertTrue(r.faults.all { it.wheel == RL && it.ratioBefore!! in 0.99..1.01 })
        assertTrue(r.faults.dropLast(1).all { it.afterClear == true } && r.faults.last().latchedS == null)
        assertEquals(0, r.stalls.sum() + r.deviations)
        assertEquals("not 184", 123.5, r.maxKmh, 1.5)

        // Counted turns, without those that nobody saw: for the second one the recording began 5.5 s after the clear.
        val since = r.faults.map { it.since!! }
        assertTrue(since.all { it.clear })
        near(listOf(304.1, 272.9, 318.3, 372.1, 314.8, 313.6), since.map { it.turns - it.estimated }, 3.0)
        near(listOf(5.0, 87.0, 17.0, 3.0, 2.0, 2.0), since.map { it.estimated }, 3.0)
        near(listOf(19.5, 23.2, 21.0, 23.6, 33.0, 33.7), since.map { it.seconds }, 0.3)
        assertTrue("${r.sameTurns()}", r.sameTurns()!!.startsWith("The faults come after a similar number of wheel turns"))
    }

    /** The rear left signal repeats with each turn in every drive, the one without a fault included; the right one does not. */
    @Test fun oncePerTurn() {
        for ((name, turns) in listOf("genesis_20261222_123527.csv.gz" to 1400, "genesis_20261222_232630.csv.gz" to 1600, "genesis_4b1_highway_faults.csv" to 1000, "genesis_4b1_city_clean.csv" to 400)) {
            val r = Recorded.analyse(name, emptyList()).report
            val o = r.oncePerTurn!!
            println("$name: ${r.lines().last { "experimental" in it.first }.second}, jump %.2f".format(o.jump))
            assertTrue("$name: ${o.turns}", o.turns > turns)
            assertEquals(name, 0.34, o.rl, 0.05)
            assertTrue("$name: RR ${o.rr}, others ${o.others}", o.rr < 0.07 && o.others < 0.07)
            assertTrue(name, o.clear && o.atOneSpot)
            assertTrue(r.rhythm()!!, "at one spot, by about 1." in r.rhythm()!!)
        }
    }

    /** A healthy car, a ring off centre, and one with a wide gap: only the last two say something, and not the same. */
    @Test fun oncePerTurnOnSimulatedRings() {
        fun ring(shape: (Double) -> Double): OncePerTurn.Result {
            val o = OncePerTurn(listOf(92, 92, 94, 94))
            val c = PulseSpeedCalculator(Vehicles.GenesisBK2.wheels!!, 2.0)
            for (n in 0 until 50 * 60) {
                val front = n * 14.3
                val rear = front * 94 / 92 * 0.983
                val rl = rear + shape(rear / 94 % 1)
                o.onStep(c.onFrame(n * 20L, listOf(front, front + 0.4, rl, rear + 0.3).map { ((it + 5).toLong() % 255).toInt() }.toIntArray()))
            }
            return o.result()!!
        }
        assertTrue(ring { 0.0 }.let { !it.clear && it.rl < 0.05 })
        assertTrue(ring { 0.4 * kotlin.math.sin(2 * Math.PI * it) }.let { it.clear && !it.atOneSpot })
        val crack = ring { 1.1 * (it - 0.5) }
        assertTrue(crack.clear && crack.atOneSpot)
        assertEquals(1.1, crack.jump, 0.15)
    }
}
