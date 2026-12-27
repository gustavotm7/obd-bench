package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Before and after a repair, and the tyres by the car's own speed. */
class CompareAndCalibrateTest {
    @Test fun beforeAndAfter() {
        val city = Recorded.analyse("genesis_4b1_city_clean.csv", emptyList()).report
        val night = Recorded.analyse("genesis_20261222_232630.csv.gz").report
        // Given in either order, the older one is "before".
        val worse = DriveComparison(night, city)
        assertEquals(city, worse.before)
        assertEquals(DriveComparison.Outcome.STILL_THERE, worse.outcome)
        assertTrue(worse.verdict, worse.verdict.startsWith("6 RL fault(s) in the later drive, 0 in the earlier one. The RL ring has an uneven gap (before: step of 0.") && worse.verdict.endsWith("Not fixed."))
        assertTrue(worse.toText(), "Turns to the fault: — → 310, 3" in worse.toText() && "At the start: fine → already latched" in worse.toText())

        // The city drive as if after the repair: no fault, but the ring still shows. That is no repair.
        val same = DriveComparison(night, city.copy(startWallMs = night.startWallMs + 1))
        assertEquals(same.verdict, DriveComparison.Outcome.STILL_THERE, same.outcome)
        assertTrue(same.verdict, same.verdict.startsWith("No fault in the later drive, but the RL ring has an uneven gap (before: step of 0.") && same.verdict.endsWith("Not fixed."))

        // With the spacer and without: the setups stand first, and the step is the same.
        fun drive(n: String) = Recorded.analyse(n).report to Setup.read(Recorded.text(n))
        val (withSpacer, s1) = drive("genesis_20261222_123527.csv.gz")
        val (without, s2) = drive("genesis_20261226_180853.csv.gz")
        val c = DriveComparison(without, withSpacer, s2, s1)
        println(c.toText())
        assertEquals(listOf("Sensor", "Spacer", "Axle / ring", "Tone ring RL", "Extra gap, approx."), c.rows.take(5).map { it.what })
        assertEquals("1.6 mm" to "none", c.rows[1].before to c.rows[1].after)
        assertEquals(c.verdict, DriveComparison.Outcome.STILL_THERE, c.outcome)

        // A new axle, through town: the ring is judged at once, the highway is still to come.
        val b = Bench()
        b.drive(90.0, kmh4(50.0))
        val town = b.report.build().copy(startWallMs = night.startWallMs + 1)
        val good = DriveComparison(night, town)
        assertEquals(good.verdict, DriveComparison.Outcome.RING_GOOD, good.outcome)
        assertTrue(good.verdict, "The RL ring is healthy (before: step of 0." in good.verdict && "Too short to judge the fault: never above 95 km/h (needs 20 km)." in good.verdict && "Read the ABS codes" in good.verdict)
        assertEquals(DriveComparison.Outcome.FIXED, DriveComparison(night, town.copy(fastKm = 21.0)).outcome)

        val short = Bench().apply { drive(20.0, kmh4(50.0)) }.report.build().copy(startWallMs = night.startWallMs + 1)
        assertEquals(DriveComparison.Outcome.NOT_PROVEN, DriveComparison(night, short).outcome)
    }

    @Test fun oneSpeedIsAFirstIdeaOnly() {
        val c = ObdCalibration()
        assertNull(c.estimate())
        assertFalse("not steady", c.add(69.0, 66.0, 68.5, 2.0))
        assertFalse("too slow", c.add(20.0, 20.0, 20.0, 2.0))
        // The only pair in the logs of 22 December: 69 km/h at 17.47 pulses per frame.
        assertTrue(c.add(69.0, 17.48 * 50 / 92 * 7.2, 17.46 * 50 / 92 * 7.2, 2.0))
        val one = c.estimate()!!
        assertEquals(2.019, one.circumferenceM, 0.001)
        assertTrue(one.provisional)
        c.add(90.0, 89.1, 89.1, 2.0)
        assertTrue(c.estimate()!!.provisional)
        c.add(110.0, 108.9, 108.9, 2.0)
        assertFalse("three speeds that agree", c.estimate()!!.provisional)
        c.add(130.0, 120.0, 120.0, 2.0)
        assertTrue("one that does not", c.estimate()!!.provisional)
    }

    /** Live: the car's speed is read between the windows, the recording goes on, and nothing is lost. */
    @Test fun theCarsOwnSpeedWhileRecording() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val log = SessionLogger(Files.createTempDirectory("cal").toFile(), "GenesisBK2")
        val session = ElmSession(scope, log)
        val car = DemoTransport(responseDelayMs = 10, speedKmh = 90.0)
        session.connect(car, Vehicles.GenesisBK2)
        val obd = ObdService(session, log, Vehicles.GenesisBK2)
        // The app reckons with tyres that are 4 % too small.
        val m = WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 1.92, carSpeed = { obd.readLive(listOf(0x0D))[0x0D]?.value })
        m.start()
        withTimeout(20_000) { while (m.state.value.frontKmh2s == null) delay(20) }
        m.calibrate(true)
        withTimeout(30_000) { while ((m.state.value.calibration?.samples ?: 0) < 3) delay(20) }
        val s = m.state.value
        assertEquals(90.0, s.carKmh!!, 0.0)
        assertEquals("the demo car's tyres", 2.0, s.calibration!!.circumferenceM, 0.02)
        assertTrue(s.calibration.provisional)
        m.calibrate(false)
        m.stop()
        m.join()
        val r = m.state.value.report!!
        assertEquals(r.toText(), 0.0, r.missedS, 0.0)
        assertEquals(0, r.faults.size + r.stalls.sum() + r.deviations)
        assertFalse(m.state.value.calibrating)
        session.disconnect()
    }
}
