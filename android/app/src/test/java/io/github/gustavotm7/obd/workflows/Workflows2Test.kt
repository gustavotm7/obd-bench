package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.wheels.FaultSummary
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.Setup
import io.github.gustavotm7.obd.wheels.Since
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Analysis2Test {
    private fun top(f: List<Finding>) = f.first()
    private val cold = KoeoReadings(0.0, 12.0, 13.0, 12.0, 101.0, 101.0, 15.0, 0.2)

    @Test fun sensorSanity() {
        assertTrue(SensorSanity.evaluate(cold).none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertTrue(top(SensorSanity.evaluate(cold.copy(map = 94.0))).title.startsWith("MAP 94 kPa vs barometric"))
        val iatOff = SensorSanity.evaluate(cold.copy(iat = 31.0))
        assertTrue(iatOff.first { it.title.startsWith("Temperature sensors differ") }.detail.contains("Intake air is the odd one out"))
        assertTrue(SensorSanity.evaluate(cold.copy(ect = -40.0)).any { it.title == "Coolant reads -40 °C" })
        assertEquals("The engine is running", top(SensorSanity.evaluate(cold.copy(rpm = 800.0))).title)
        assertTrue(SensorSanity.evaluate(cold.copy(ect = 85.0)).any { it.title.startsWith("Engine not cold") })
        assertTrue(SensorSanity.evaluate(cold.copy(maf = 3.0)).any { it.title.startsWith("MAF reads 3.00") })
    }

    private fun curve(minutes: Int, f: (Double) -> Double) = (0..minutes * 6).map { TempSample(it * 10.0, f(it * 10.0)) }

    @Test fun warmUp() {
        // Healthy: 15 → 90 °C in ~9 min, then holds.
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 7.2, 90.0) }).first().title.startsWith("Reached 80 °C in"))
        // Stuck open: rises to 62 °C and stalls.
        assertTrue(top(WarmUpAnalysis.evaluate(curve(20) { t -> minOf(15 + t / 10, 62.0) })).title.contains("thermostat stuck open"))
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 5, 115.0) }).any { it.title.startsWith("Overheating") })
    }

    private fun pull(lambdaUnderBoost: Double, timingDrop: Boolean): List<PullSample> = (0..40).map { i ->
        val rpm = 2000.0 + i * 110
        val boost = minOf(1.0, i * 0.08)
        PullSample(i * 0.25, rpm, 101 + boost * 100, 101.0, 30.0 + i * 0.2, if (timingDrop && i == 20) 2.0 else 10.0, 95.0,
            if (boost > 0.3) lambdaUnderBoost else 1.0, rpm / 30)
    }

    @Test fun turboPull() {
        val good = PullAnalysis.evaluate(pull(0.79, false))
        assertTrue(good.any { it.title.startsWith("Peak boost 1.00 bar") })
        assertTrue(good.any { it.title == "Mixture rich under boost (λ ≤ 0.79)" })
        assertTrue(good.none { it.severity == Severity.BAD })
        assertEquals("Lean under boost: λ up to 0.92", top(PullAnalysis.evaluate(pull(0.92, false))).title)
        assertTrue(PullAnalysis.evaluate(pull(0.79, true)).any { it.title.startsWith("Timing pulled 8°") })
        // One lean reading between rich ones is the start of the pull, not a lean engine.
        val once = pull(0.79, false).let { l -> val n = l.indexOfFirst { it.map - it.baro > 30 }; l.mapIndexed { i, x -> if (i == n) x.copy(lambda = 1.0) else x } }
        assertTrue(PullAnalysis.evaluate(once).any { it.title.startsWith("Mixture rich under boost") })
        // Timing that was not read, or only now and then, is not "no drops".
        for (p in listOf(pull(0.79, true).map { it.copy(timing = null) }, pull(0.79, true).filterIndexed { i, _ -> i % 4 == 0 })) {
            val f = PullAnalysis.evaluate(p)
            assertTrue(f.toString(), f.none { it.title == "No sudden timing drops" } && f.any { it.title.startsWith("The timing was not read often enough") })
        }
        assertEquals("No full-throttle pull recorded", top(PullAnalysis.evaluate(pull(0.79, false).map { it.copy(tps = 20.0) })).title)
    }

    private fun fault(kmh: Double?, turns: Double = 318.0) = FaultSummary(RL, 0, kmh, 1.0, null, null, Since(true, 21.0, turns, 0.0, turns * 2 / 1000))
    private val fixed = WheelDrive(emptyList(), 35.0, 1500.0, rlRr = 1.0, cleared = true, codes = emptyList())

    @Test fun wheelDrive() {
        val f = WheelDriveAnalysis.evaluate(WheelDrive(listOf(fault(104.0)), 12.0, 45.0, cleared = true, codes = listOf("C1207" to "Status F8")))
        assertEquals("RL fault reproduced at 104 km/h", f.first().title)
        assertTrue(f.first().detail, "318 wheel turns since the clear" in f.first().detail && "Measure the air gap" in f.first().detail && "49600-2M400" in f.first().detail)
        assertTrue("the byte as it is", f.any { it.title == "ABS code C1207" && it.detail == "Status F8" })
        assertTrue("seconds for a short one", f.any { it.title == "45 s recorded" })
        // It also failed at 69 km/h: any speed counts.
        assertEquals("RL fault reproduced at 69 km/h", WheelDriveAnalysis.evaluate(WheelDrive(listOf(fault(69.0)), 0.0, 30.0)).first().title)
        assertEquals("RL fault reproduced at ? km/h", WheelDriveAnalysis.evaluate(WheelDrive(listOf(fault(null)), 0.0, 30.0)).first().title)
    }

    /** Fixed needs all of it: far enough and fast enough, left like right, codes cleared before and none after. */
    @Test fun whenItIsFixed() {
        fun first(d: WheelDrive) = WheelDriveAnalysis.evaluate(d).first()
        assertEquals("No fault in 35.0 km above 95 km/h: this looks fixed", first(fixed).title)
        fun but(fastKm: Double = 35.0, rlRr: Double? = 1.0, cleared: Boolean = true, codes: List<Pair<String, String>>? = emptyList(), ring: String? = null, tooShort: String? = null) =
            first(WheelDrive(emptyList(), fastKm, 3600.0, rlRr = rlRr, cleared = cleared, codes = codes, ringResult = ring, ringDetail = if (ring == null) "" else "RL: one sharp step.", tooShort = tooShort))
        assertEquals("an hour of town is no proof", "Too short to judge the fault: only 2 s above 95 km/h (needs 20 km).", but(tooShort = "Too short to judge the fault: only 2 s above 95 km/h").detail)
        assertEquals("Left / right is 0.970 on straights (needs 0.99 to 1.01).", but(rlRr = 0.97).detail)
        assertEquals("Not enough straight road to compare left and right.", but(rlRr = null).detail)
        assertEquals("The codes were not cleared before.", but(cleared = false).detail)
        assertEquals("The ABS codes could not be read.", but(codes = null).detail)
        for (d in listOf(but(tooShort = "Too short"), but(rlRr = 0.97), but(rlRr = null), but(cleared = false), but(codes = null))) assertEquals(Severity.WARN to "No fault, but not proven fixed", d.severity to d.title)
        assertEquals("The fault came back: C1207 is stored again", but(codes = listOf("C1207" to "Status E8")).title)
        assertEquals("another code is another matter", Severity.WARN, but(codes = listOf("C1513" to "Status 20")).severity)
        val healthy = WheelDriveAnalysis.evaluate(WheelDrive(emptyList(), 1.0, 90.0, rlRr = 1.0, cleared = true, codes = emptyList(), ringHealthy = true, tooShort = "Too short"))
        assertTrue(healthy.any { it.severity == Severity.OK && it.title == "The RL ring is healthy" } && healthy.first().title == "No fault, but not proven fixed")
    }

    /** "No fault" and "healthy ring" are two results. With a bad ring nothing is OK, however long and fast the drive was. */
    @Test fun aBadRingIsNeverOk() {
        val ring = "the RL ring has an uneven gap"
        for (d in listOf(
            WheelDrive(emptyList(), 35.0, 1500.0, rlRr = 1.0, cleared = true, codes = emptyList(), ringResult = ring, ringDetail = "One space is wider."),
            WheelDrive(emptyList(), 0.1, 270.0, rlRr = 1.0, cleared = true, codes = emptyList(), ringResult = ring, ringDetail = "One space is wider.", tooShort = "Too short to judge the fault: only 2 s above 95 km/h", setup = Setup("new", 0.0)),
        )) {
            val f = WheelDriveAnalysis.evaluate(d)
            assertEquals(Severity.BAD to "No fault this drive, but the RL ring has an uneven gap. Not fixed.", f.first().severity to f.first().title)
            assertTrue(f.toString(), f.none { it.severity == Severity.OK })
            // It is about the teeth: nobody is sent to the sensor, the spacer or the air gap.
            assertTrue(f.toString(), f.none { x -> listOf("air gap from sensor", "Measure", "suspect").any { it in x.detail } })
        }
        val both = WheelDriveAnalysis.evaluate(WheelDrive(listOf(fault(116.0)), 1.0, 60.0, ringResult = ring, ringDetail = "One space is wider."))
        assertEquals(listOf("RL fault reproduced at 116 km/h", "The RL ring has an uneven gap"), both.filter { it.severity == Severity.BAD }.map { it.title })
        assertTrue(both.first().detail, both.first().detail.endsWith("The ring explains it, see below."))
    }

    /** The air gap counts as the user measured it; the app recommends no spacer. */
    @Test fun theMeasuredAirGap() {
        fun detail(s: Setup) = WheelDriveAnalysis.evaluate(WheelDrive(listOf(fault(116.0)), 1.0, 60.0, setup = s)).first().detail
        assertTrue("Measure the air gap from sensor to ring" in detail(Setup("new", 1.6)))
        assertTrue("1.1 mm, is right: suspect the tone ring" in detail(Setup("new", 1.6, 1.1)))
        assertTrue("2.1 mm, is outside the shop manual's 0.5–1.5 mm" in detail(Setup("new", 0.0, 2.1)))
        for (s in listOf(Setup(), Setup("new", 1.6), Setup("new", 0.0, 2.1))) assertFalse("spacer" in detail(s))
    }

    @Test fun driveCycleHints() {
        assertTrue(DriveCycleHints.hint("Evaporative system").contains("Cold start"))
        assertTrue(DriveCycleHints.hint("O2 sensor heater").contains("idle"))
    }
}
