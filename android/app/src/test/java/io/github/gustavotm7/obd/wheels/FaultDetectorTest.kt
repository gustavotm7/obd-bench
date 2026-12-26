package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drives [FaultDetector] and [DriveReportBuilder] together with simulated frames. */
class Bench {
    val calc = PulseSpeedCalculator(Vehicles.GenesisBK2.wheels!!, 2.0)
    val det = FaultDetector()
    val report = DriveReportBuilder(0, calc)
    val sim = Sim()
    val events = mutableListOf<WheelEvent>()
    private val frozen = DoubleArray(4) { Double.NaN }
    private val invalid = BooleanArray(4)

    /** The wheel gives no pulses any more, without the ABS module saying so. */
    fun freeze(w: Int) { frozen[w] = sim.hold(w) }

    /** The ABS module marks the wheel's signal as invalid, as it does on the car. */
    fun flag(w: Int) { invalid[w] = true }
    fun release(w: Int) { frozen[w] = Double.NaN; invalid[w] = false }

    fun drive(seconds: Double, kmh: DoubleArray) {
        repeat((seconds * 50).toInt()) {
            val (t, n) = sim.frame(kmh)
            for (w in 0 until 4) if (!frozen[w].isNaN()) {
                sim.set(w, frozen[w])
                n[w] = (frozen[w].toLong() % 255).toInt()
            }
            for (w in 0 until 4) if (invalid[w]) n[w] = 0xFF
            val s = calc.onFrame(t, n)
            val e = det.onStep(s, t, n.joinToString(" ") { "%02X".format(it) })
            report.onStep(s, e, det)
            events += e
        }
    }

    fun count(t: EventType) = events.count { it.type == t }
}

class FaultDetectorTest {
    @Test fun healthyDriveHasNoEvents() {
        val b = Bench()
        b.drive(30.0, doubleArrayOf(80.0, 80.0, 79.92, 80.0))
        assertTrue(b.events.map { it.message }.toString(), b.events.isEmpty())
    }

    @Test fun abSLatchIsOneOnsetNotContinuousDropout() {
        // As on the highway log: RL matches RR, then goes to FF and stays there for a minute.
        val b = Bench()
        b.drive(20.0, kmh4(102.0))
        b.flag(RL)
        b.drive(60.0, kmh4(102.0))
        assertEquals(1, b.count(EventType.FAULT_ONSET))
        assertEquals(0, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.DEVIATION))
        val onset = b.events.first { it.type == EventType.FAULT_ONSET }
        assertEquals(RL, onset.wheel)
        assertEquals(102.0, onset.speedKmh!!, 1.0)
        assertEquals(1.0, onset.ratioBefore!!, 0.01)
        assertTrue(b.det.latched(RL))
        // Snapshot: 2 s before it at 50 frames/s, plus the three frames that confirm it.
        assertEquals(103, onset.snapshot.size)
        assertTrue(onset.snapshot.first().tMs <= onset.tMs - 1980)
        val r = b.report.build()
        assertEquals(1, r.onsets[RL])
        assertEquals(60.0, r.latchedS[RL], 0.6)
        assertEquals(102.0, r.faults[0].speedKmh!!, 1.0)
    }

    @Test fun resumeAfterClearIsCredited() {
        val b = Bench()
        b.drive(20.0, kmh4(100.0))
        b.flag(RL)
        b.drive(10.0, kmh4(100.0))
        b.det.lastClearMs = b.sim.t
        b.drive(2.0, kmh4(100.0)) // the module takes a moment to release it
        b.release(RL)
        b.drive(10.0, kmh4(100.0))
        val resumed = b.events.single { it.type == EventType.RESUMED }
        assertEquals(true, resumed.afterClear)
        assertTrue(!b.det.latched(RL))
        val r = b.report.build()
        assertEquals(12.0, r.faults.single().latchedS!!, 0.2)
        assertEquals(0, b.count(EventType.DEVIATION))
    }

    @Test fun threeHighwayFaultsWithHealthyStraightsBetween() {
        val b = Bench()
        val healthy = doubleArrayOf(100.0, 100.0, 99.9, 100.0)
        for (speed in listOf(100.0, 115.0, 102.0)) {
            b.drive(60.0, healthy)
            b.drive(5.0, doubleArrayOf(speed, speed, speed * 0.999, speed))
            b.flag(RL)
            b.drive(20.0, kmh4(speed))
            b.det.lastClearMs = b.sim.t
            b.release(RL)
        }
        b.drive(30.0, healthy)
        val r = b.report.build()
        assertEquals(listOf(100.0, 115.0, 102.0), r.faults.map { Math.round(it.speedKmh!!).toDouble() })
        assertEquals(0.999, r.rlRrStraight!!, 0.0005)
        assertEquals(0, r.stalls.sum())
        assertTrue(r.verdict(), r.verdict().startsWith("RL 3 fault(s) at 100, 115, 102 km/h"))
    }

    /** FF from the first frame on is the fault of an earlier drive. The next one is new again. */
    @Test fun latchedAtTheStartIsNoNewFault() {
        val b = Bench()
        b.flag(RL)
        b.drive(10.0, kmh4(100.0))
        assertEquals(listOf(EventType.LATCHED_AT_START), b.events.map { it.type })
        assertTrue(b.det.latched(RL))
        b.det.lastClearMs = b.sim.t
        b.release(RL)
        b.drive(20.0, kmh4(100.0))
        b.flag(RL)
        b.drive(5.0, kmh4(100.0))
        val r = b.report.build()
        assertEquals(1, r.faults.size)
        assertEquals(listOf(RL), r.latchedAtStart)
        assertTrue(r.verdict(), r.verdict().startsWith("RL already latched at the start · RL 1 fault(s) at 100 km/h"))
        assertEquals(0, b.count(EventType.STALL) + b.count(EventType.DEVIATION))
    }

    /** Two damaged frames are no fault, and the pulses around them are not lost for long. */
    @Test fun twoFramesOfFfAreNoFault() {
        val b = Bench()
        b.drive(10.0, kmh4(100.0))
        b.flag(RL)
        b.drive(0.04, kmh4(100.0))
        b.release(RL)
        b.drive(10.0, kmh4(100.0))
        assertEquals(b.events.map { it.message }.toString(), 0, b.events.size)
        assertEquals(1.0, b.report.build().rlRrStraight!!, 0.0015)
    }

    /** A cable that breaks while the car stands: FF is never a count, so this needs no other wheel to move. */
    @Test fun aFaultAtStandstill() {
        val b = Bench()
        b.drive(5.0, kmh4(0.0))
        b.flag(RL)
        b.drive(1.0, kmh4(0.0))
        assertEquals(1, b.count(EventType.FAULT_ONSET))
        assertEquals(0.0, b.report.build().faults.single().speedKmh!!, 0.0)
    }

    /** The signal is gone and the module has not noticed (yet). */
    @Test fun noPulsesWithoutTheFlagIsAFaultToo() {
        val b = Bench()
        b.drive(20.0, kmh4(102.0))
        b.freeze(RL)
        b.drive(5.0, kmh4(102.0))
        assertEquals(1, b.count(EventType.FAULT_ONSET))
        b.flag(RL) // now it has: still the same fault
        b.drive(5.0, kmh4(102.0))
        assertEquals(1, b.count(EventType.FAULT_ONSET))
        assertEquals(102.0, b.report.build().faults.single().speedKmh!!, 1.0)
    }

    @Test fun oneFrameStallIsAStallNotAFault() {
        val b = Bench()
        b.drive(10.0, kmh4(50.0)) // ~13 pulses per frame
        b.freeze(RL)
        b.drive(0.02, kmh4(50.0))
        b.release(RL)
        b.drive(5.0, kmh4(50.0))
        assertEquals(1, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.FAULT_ONSET))
        assertEquals(RL, b.events.first().wheel)
    }

    @Test fun shortFreezeBelowHalfASecondIsAStall() {
        val b = Bench()
        b.drive(10.0, kmh4(60.0))
        b.freeze(RR)
        b.drive(0.3, kmh4(60.0))
        b.release(RR)
        b.drive(5.0, kmh4(60.0))
        assertEquals(1, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.FAULT_ONSET))
    }

    @Test fun noFaultWhenTheCarStops() {
        val b = Bench()
        b.drive(10.0, kmh4(40.0))
        b.drive(10.0, kmh4(0.0))
        b.drive(10.0, kmh4(3.0))
        assertTrue(b.events.isEmpty())
    }

    @Test fun deviationOnStraight() {
        val b = Bench()
        b.drive(6.0, doubleArrayOf(60.0, 60.0, 58.0, 60.0)) // RL −3.3 %
        assertEquals(1, b.count(EventType.DEVIATION))
    }

    @Test fun noDeviationInATurn() {
        val b = Bench()
        b.drive(6.0, doubleArrayOf(57.6, 62.4, 57.6, 62.4))
        assertEquals(0, b.count(EventType.DEVIATION))
    }

    @Test fun onsetCarriesWallTime() {
        val b = Bench()
        b.drive(5.0, kmh4(100.0))
        b.freeze(RL)
        b.drive(1.0, kmh4(100.0))
        assertNotNull(b.events.single().snapshot.lastOrNull())
    }
}
