package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseSpeedCalculatorTest {
    private val cfg = Vehicles.GenesisBK2.wheels!!
    private fun calc() = PulseSpeedCalculator(cfg, 2.0)

    /** 0 to 254: FF is not a count on this car. */
    @Test fun unwrapsTheCounters() {
        val c = calc()
        c.onFrame(0, intArrayOf(250, 0, 0, 0))
        val s = c.onFrame(20, intArrayOf(5, 0, 0, 0))
        assertEquals(10, s.deltas!![0]) // 250 … 254, 0 … 5
        assertEquals(0, s.deltas[1])
    }

    @Test fun firstFrameHasNoDeltasOrSpeed() {
        val s = calc().onFrame(0, intArrayOf(1, 2, 3, 4))
        assertNull(s.deltas)
        assertNull(s.speeds)
        assertTrue(s.reset)
    }

    @Test fun simulated36KmhGives36() {
        // 36 km/h with 2.00 m and 94 pulses/rev: 470 pulses/s, exactly 235 per 0.5 s window.
        val c = calc()
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(36.0)); last = c.onFrame(t, n) }
        for (i in 0 until 4) {
            assertEquals("wheel $i", "36.0", "%.1f".format(java.util.Locale.US, last!!.speeds!![i]))
            assertEquals("wheel $i (2 s)", "36.0", "%.1f".format(java.util.Locale.US, last.longSpeeds!![i]))
        }
    }

    @Test fun countingTeethInsteadOfPulsesWouldDoubleTheSpeed() {
        // The bug seen on the car: with 47 instead of 94, highway driving read ~200 km/h.
        val wrong = PulseSpeedCalculator(cfg.copy(pulsesPerTooth = 1), 2.0)
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(100.0)); last = wrong.onFrame(t, n) }
        assertEquals(200.0, last!!.longSpeeds!![RR], 0.5)
    }

    @Test fun speedThroughManyWraps() {
        val c = calc()
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(1000) { val (t, n) = sim.frame(kmh4(180.0)); last = c.onFrame(t, n) } // ~47 pulses/frame
        assertEquals(180.0, last!!.longSpeeds!![FL], 0.2)
        assertTrue(!last.reset)
    }

    /** Frames as the phone gets them: late, in bursts, some lost, with a pause every 1.5 s. The speed must not care. */
    @Test fun burstsAndLostFramesDoNotChangeTheSpeed() {
        val random = java.util.Random(5)
        for (kmh in listOf(20.0, 45.0, 68.0, 90.0, 107.7, 115.0, 118.0, 140.0, 180.0)) {
            val c = calc()
            val sim = Sim()
            var arrived = 0L
            var max = 0.0
            var min = 999.0
            var pulses = 0L
            var last: IntArray? = null
            var truth = 0L
            repeat(4_000) { n ->
                val (t, counts) = sim.frame(kmh4(kmh))
                last?.let { truth += ((counts[FL] - it[FL] + 255) % 255).toLong() }
                last = counts
                val inWindow = n % 81
                if (inWindow < 6 || random.nextInt(60) == 0) return@repeat // the adapter does not listen, or a frame is lost
                // Up to 0.4 s late, but in order; punctual at the start of a window.
                val late = if (inWindow == 6) 0 else if (random.nextInt(25) == 0) random.nextInt(400) else random.nextInt(12)
                arrived = maxOf(arrived, t + late)
                if (inWindow == 6) { c.windowStarts(); arrived = maxOf(arrived, t) }
                val s = c.onFrame(arrived, counts)
                s.deltas?.let { pulses += it[FL].toLong() }
                s.bridge?.let { pulses += it.pulses[FL].toLong() }
                s.speeds?.let { max = maxOf(max, it[FL]); min = minOf(min, it[FL]) }
            }
            assertTrue("$kmh km/h: $min to $max", min > kmh * 0.94 && max < kmh * 1.06)
            // At 70, 110 and 140 km/h a pause fits two numbers of frames equally well. Even then it is close.
            assertEquals("$kmh km/h, pulses", truth.toDouble(), pulses.toDouble(), truth * 0.01)
        }
    }

    /** As in the car while codes are cleared: close to a second without a frame, at a speed where the counters begin again six times. */
    @Test fun pulsesOfABreakAreKnownAfterwards() {
        for (gap in listOf(320L, 640L, 960L, 1_900L)) for (brake in listOf(0.0, -12.0, 9.0)) {
            val c = calc()
            val sim = Sim()
            var v = 115.0
            repeat(100) { val (t, n) = sim.frame(kmh4(v)); c.onFrame(t, n) }
            val from = sim.hold(RL)
            repeat((gap / 20).toInt() - 1) { v += brake * 0.02; sim.frame(kmh4(v)) } // nobody listens; the car brakes or speeds up
            c.windowStarts()
            val (t, n) = sim.frame(kmh4(v))
            val s = c.onFrame(t, n)
            assertTrue(s.reset)
            assertNull(s.deltas)
            val real = sim.hold(RL) - from
            var b: Bridge? = null
            repeat(10) { val (t2, n2) = sim.frame(kmh4(v)); c.onFrame(t2, n2).bridge?.let { b = it } }
            assertEquals("$gap ms, $brake km/h per s", real, b!!.pulses[RL].toDouble(), 1.0)
            assertEquals(gap, b.ms)
        }
    }

    @Test fun tooLongABreakIsLost() {
        val c = calc()
        val sim = Sim()
        repeat(50) { val (t, n) = sim.frame(kmh4(36.0)); c.onFrame(t, n) }
        val (t, n) = sim.frame(kmh4(36.0), periodMs = 4_000)
        assertTrue(c.onFrame(t, n).reset)
        repeat(50) { val (t2, n2) = sim.frame(kmh4(36.0)); assertNull(c.onFrame(t2, n2).bridge) }
    }

    @Test fun circumferenceScalesSpeed() {
        val c = PulseSpeedCalculator(cfg, 2.1)
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(36.0)); last = c.onFrame(t, n) }
        assertEquals(36.0 * 2.1 / 2.0, last!!.speeds!![FL], 0.05)
    }

    @Test fun theJumpToFfIsNotCountedAsPulses() {
        // From the highway fixture: 00 55 3B 9C → 1B 6F FF B6, then RL stays FF until the code is cleared.
        val c = calc()
        c.onFrame(0, intArrayOf(0x00, 0x55, 0x3B, 0x9C))
        val s = c.onFrame(15, intArrayOf(0x1B, 0x6F, 0xFF, 0xB6))
        assertEquals(listOf(27, 26, 0, 26), s.deltas!!.toList())
        assertTrue(s.invalid[RL] && !s.counted[RL])
        assertEquals(0, c.onFrame(46, intArrayOf(0x35, 0x89, 0xFF, 0xD0)).deltas!![RL])
        // The first count after it says nothing about the way since the last one.
        val back = c.onFrame(60, intArrayOf(0x4F, 0xA3, 0x20, 0xEA))
        assertEquals(0, back.deltas!![RL])
        assertTrue(!back.invalid[RL] && !back.counted[RL])
    }

    /** One wheel turned by hand, the others stand: every pulse counts, however quick. */
    @Test fun oneWheelTurnedByHand() {
        val c = calc()
        var total = 0
        c.onFrame(0, intArrayOf(0, 0, 0, 0))
        for (n in 1..470) total += c.onFrame(n * 20L, intArrayOf(0, 0, n * 3 % 255, 0)).deltas!![RL]
        assertEquals("15 turns", 15 * 94, total)
    }
}
