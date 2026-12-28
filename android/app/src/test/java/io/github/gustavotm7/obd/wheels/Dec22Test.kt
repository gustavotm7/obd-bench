package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.RecordedDrive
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

    /** Each of these logs is one drive, also where the recording was stopped and started again, or the phone slept. */
    fun drive(name: String): RecordedDrive = LogReader.readDrives(text(name).lineSequence(), absRequest = "7D1").single()

    fun analyse(name: String, clears: List<Long>? = null): LogAnalysisResult {
        val d = drive(name)
        return LogAnalysis.analyse(d.frames, Vehicles.GenesisBK2.wheels!!, 2.0, clears ?: d.clears)
    }
}

/**
 * Drives of 22 and 26 December 2026 with the suspected cracked ring at the rear left. The numbers are those of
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
        val first = r.faults[0].since!!
        assertEquals("counted, without the break", 1061.0, first.turns - first.estimated, 5.0)
        assertEquals(27.6, first.unseenS, 0.2)
    }

    @Test fun night() {
        val a = Recorded.analyse("genesis_20261222_232630.csv.gz")
        val r = a.report
        println(r.toText())
        println(r.sameTurns())
        println(r.ringDetail())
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

    /**
     * No fault, and yet not fixed: the new sensor without a spacer, and the same step. The app slept for 205 s in this
     * drive; then the frames of long ago arrived all at once, partly damaged.
     */
    @Test fun noFaultIsNotAHealthyRing() {
        val a = Recorded.analyse("genesis_20261226_180853.csv.gz")
        val r = a.report
        println(r.toText())
        println(r.verdict())
        assertEquals(13285, r.frames)
        assertEquals(a.events.map { it.message }.toString(), 0, r.faults.size + r.stalls.sum() + r.deviations + r.latchedAtStart.size)
        assertEquals(96.8, r.maxKmh, 1.0)
        assertEquals("the sleep, without the frames that were kept of it", 200.7, r.missedS, 1.0)
        assertEquals(47.0, r.framesPerS, 2.5)
        assertEquals("nothing made up in it", 2.15, r.distanceKm, 0.1)
        assertEquals(2.0, r.fastS, 1.5)
        assertTrue(r.verdict(), r.verdict().startsWith("No fault this drive, but the RL ring has an uneven gap. Not fixed. RL/RR on straights 1.000. Too short to judge the fault: only "))
        assertTrue(r.verdict(), " s above 95 km/h" in r.verdict() && "OK" !in r.verdict())
    }

    /** The C1207 test of 28 December: a fault at only 52 km/h, after 1.9 km that never went above 76. No highway is needed for it. */
    @Test fun aFaultInTown() {
        val a = Recorded.analyse("genesis_20261228_174721.csv.gz")
        val r = a.report
        println(r.toText())
        assertEquals(6798, r.frames)
        assertEquals(a.events.map { it.message }.toString(), 1, r.faults.size + r.stalls.sum() + r.deviations)
        val f = r.faults.single()
        assertEquals(RL, f.wheel)
        assertEquals(51.8, f.speedKmh!!, 1.0)
        assertEquals(76.4, r.maxKmh, 1.0)
        assertEquals("since the clear", 951.0, f.since!!.turns, 4.0)
        assertTrue(f.since!!.clear)
        assertEquals(0.86, kotlin.math.abs(r.ring(RL)!!.step), 0.04)
        assertEquals("the RL ring has an uneven gap", r.ringResult())
        assertTrue(r.verdict(), r.verdict().startsWith("RL 1 fault(s) at 52 km/h"))
    }

    /** What the owner noted about the three drives is in the logs. */
    @Test fun setups() {
        assertEquals(Setup("new", 1.6, null, "suspected cracked tone ring"), Recorded.drive("genesis_20261222_123527.csv.gz").setup)
        assertEquals("sensor: new · no spacer · air gap not measured · ring: suspected cracked tone ring", Recorded.drive("genesis_20261226_180853.csv.gz").setup.text())
        assertTrue(Recorded.drive("genesis_4b1_city_clean.csv").setup.isEmpty)
    }

    /** The rear left ring shows in every drive, the one without a fault included; no other wheel has anything like it. */
    @Test fun oneSharpStepPerTurn() {
        for ((name, turns) in listOf("genesis_20261226_180853.csv.gz" to 750, "genesis_20261222_123527.csv.gz" to 1400, "genesis_20261222_232630.csv.gz" to 1600, "genesis_4b1_highway_faults.csv" to 1000, "genesis_4b1_city_clean.csv" to 400)) {
            val r = Recorded.analyse(name, emptyList()).report
            println("$name: " + r.rings!!.joinToString(" | ") { "${WHEELS[it.wheel]} ${it.shape} step %.2f, once %.3f, others %.3f, %.0f turns".format(it.step, it.once, it.background, it.turns) })
            val rl = r.ring(RL)!!
            assertTrue("$name: ${rl.turns}", rl.turns > turns)
            assertEquals(name, RingProfile.Shape.STEP, rl.shape)
            assertEquals(name, 47, rl.teeth.size)
            assertTrue("$name: step ${rl.step}", rl.step in -1.1..-0.65)
            assertEquals(name, 0.34, rl.once, 0.05)
            assertTrue("$name: ${rl.background}", rl.background < 0.07)
            for (p in r.rings.filter { it.wheel != RL }) {
                assertEquals("$name ${WHEELS[p.wheel]}", RingProfile.Shape.FLAT, p.shape)
                assertTrue("$name ${WHEELS[p.wheel]}: ${p.step}, ${p.once}", kotlin.math.abs(p.step) < 0.25 && p.once < 0.08)
            }
            assertEquals(name, "the RL ring has an uneven gap", r.ringResult())
            // Step / 2 × 5.5 mm: the owner reckons roughly 2.5 mm.
            assertEquals(name, 2.4, rl.extraGapMm!!, 0.55)
            assertTrue(r.ringDetail()!!, "RL: one sharp step of " in r.ringDetail()!! && "by roughly 2." in r.ringDetail()!!.replace("roughly 1.9", "roughly 2.") && "(± 0.5 mm)" in r.ringDetail()!! && "neither the sensor nor a spacer causes it" in r.ringDetail()!!)
        }
    }

    /**
     * Short drives: the real ones in pieces of 100 to 300 turns. The cracked ring is a crack in each piece that says
     * anything, and with a ring off centre in its place it is that. No other wheel is ever called bad.
     */
    @Test fun shortPiecesTellTheSame() {
        val cfg = Vehicles.GenesisBK2.wheels!!
        for (offCentre in listOf(false, true)) {
            val shapes = sortedMapOf<RingProfile.Shape, Int>()
            val chance = java.util.Random(1)
            for (name in listOf("genesis_20261226_180853.csv.gz", "genesis_20261222_123527.csv.gz", "genesis_20261222_232630.csv.gz", "genesis_4b1_highway_faults.csv", "genesis_4b1_city_clean.csv")) for (turns in listOf(100, 200, 300)) {
                val calc = PulseSpeedCalculator(cfg, 2.0)
                val plain = PulseSpeedCalculator(cfg, 2.0)
                var check = RingCheck(cfg)
                var way = 0L
                var shown = 0L
                var last = -1
                Recorded.drive(name).frames.forEachIndexed { n, f ->
                    if (f.startsWindow) calc.windowStarts()
                    val c = f.data.copyOf(4)
                    if (offCentre) {
                        // It turns like the rear right one, half a pulse ahead on one side of the turn and behind on the other. Where
                        // between two pulses the wheel stands when the frame is sent is chance.
                        // Where frames are missing the counter may have gone round more than once: the calculation knows.
                        if (f.startsWindow) plain.windowStarts()
                        way += plain.onFrame(f.tMs, c.copyOf()).deltas?.get(RR) ?: if (last < 0) 0 else (c[RR] - last + 255) % 255
                        last = c[RR]
                        shown = maxOf(shown, (way + 1 + chance.nextDouble() + 0.5 * Math.sin(2 * Math.PI * way / 94)).toLong())
                        c[RL] = Math.floorMod(shown + c[RR] - way, 255L).toInt()
                    }
                    check.onStep(calc.onFrame(f.tMs, c))
                    val r = if (n % 25 == 0) check.result() else null
                    if (r != null && r[RL].turns >= turns) {
                        shapes.merge(r[RL].shape, 1, Int::plus)
                        assertTrue("$name at $n: " + r.joinToString { "${WHEELS[it.wheel]} ${it.shape} ${it.once} ${it.background}" }, r.none { it.wheel != RL && it.bad })
                        check = RingCheck(cfg)
                    }
                }
            }
            println("PIECES off centre $offCentre: $shapes")
            val right = if (offCentre) RingProfile.Shape.WAVE else RingProfile.Shape.STEP
            assertTrue("$shapes", (shapes[right] ?: 0) > if (offCentre) 20 else 60)
            assertTrue("$shapes", shapes.keys.all { it == right || it == RingProfile.Shape.UNKNOWN })
        }
    }

    /** Unwrapped with 256 steps, each wrap adds a pulse, which moves the place on the ring: the step smears away. */
    @Test fun theOldUnwrappingHidTheRing() {
        for (name in listOf("genesis_20261226_180853.csv.gz", "genesis_20261222_123527.csv.gz", "genesis_20261222_232630.csv.gz", "genesis_4b1_highway_faults.csv", "genesis_4b1_city_clean.csv")) {
            val old = LogAnalysis.analyse(LogReader.readFrames(Recorded.text(name)), Vehicles.GenesisBK2.wheels!!.copy(counterSteps = 256), 2.0).report.ring(RL)!!
            assertTrue("$name: ${old.shape}, ${old.step}", old.shape == RingProfile.Shape.FLAT && kotlin.math.abs(old.step) < 0.3)
        }
    }

    /** A healthy ring, one off centre, and one with a wide gap at each wheel; and what is too short to tell. */
    @Test fun simulatedRings() {
        fun rings(wheel: Int, seconds: Int = 60, shape: (Double) -> Double): List<RingProfile> {
            val o = RingCheck(Vehicles.GenesisBK2.wheels!!)
            val c = PulseSpeedCalculator(Vehicles.GenesisBK2.wheels!!, 2.0)
            for (n in 0 until 50 * seconds) {
                val front = n * 14.3
                val rear = front * 94 / 92 * 0.983
                val at = doubleArrayOf(front, front + 0.4, rear, rear + 0.3)
                at[wheel] += shape(at[wheel] / (if (wheel < 2) 92 else 94) % 1)
                o.onStep(c.onFrame(n * 20L, IntArray(4) { ((at[it] + 5).toLong() % 255).toInt() }))
            }
            return o.result()!!
        }
        for (w in 0 until 4) {
            assertTrue(rings(w) { 0.0 }.all { it.shape == RingProfile.Shape.FLAT })
            val off = rings(w) { 0.4 * kotlin.math.sin(2 * Math.PI * it) }
            assertEquals(WHEELS[w], RingProfile.Shape.WAVE, off[w].shape)
            val crack = rings(w) { 1.1 * (it - 0.5) }
            assertEquals(WHEELS[w], RingProfile.Shape.STEP, crack[w].shape)
            assertEquals(WHEELS[w], -0.95, crack[w].step, 0.2)
            // The others are not blamed for it.
            for (p in off + crack) if (p.wheel != w) assertTrue("${WHEELS[w]} bad, ${WHEELS[p.wheel]} ${p.shape} ${p.step}", !p.bad)
        }
        // 200 m are enough to see a crack, but not to call a ring healthy.
        assertEquals(RingProfile.Shape.STEP, rings(RL, 18) { 1.1 * (it - 0.5) }[RL].shape)
        assertEquals(RingProfile.Shape.UNKNOWN, rings(RL, 18) { 0.0 }[RL].shape)
    }

    /** A long break, like the 205 s of 26 December: neither its way nor its time is made up. */
    @Test fun aLongBreakIsLeftOut() {
        val b = Bench()
        b.det.lastClearMs = 1
        b.drive(20.0, kmh4(100.0))
        b.sim.frame(kmh4(100.0), periodMs = 205_000)
        b.calc.windowStarts()
        b.drive(20.0, kmh4(100.0))
        b.flag(RL)
        b.drive(1.0, kmh4(100.0))
        val r = b.report.build()
        assertEquals(205.0, r.missedS, 0.1)
        assertEquals("frames per second while it listened", 50.0, r.framesPerS, 0.5)
        val s = r.faults.single().since!!
        assertEquals(205.0, s.unseenS, 0.1)
        assertEquals("40 s at 100 km/h", 555.0, s.turns, 10.0)
        assertTrue(s.text(), "at least 1.11 km" in s.text() && s.text().endsWith("since the clear (205 s of it not recorded)"))
    }
}
