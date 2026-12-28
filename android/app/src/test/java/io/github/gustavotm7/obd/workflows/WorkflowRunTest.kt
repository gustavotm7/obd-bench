package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.history.Measure
import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.util.METRIC_UNIT
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.FaultyMonitor
import io.github.gustavotm7.obd.wheels.WheelMonitor
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guided tests end to end on the demo car. The demo's driver does what each step asks; the test
 * itself taps only where the car cannot show the answer, and counts those taps.
 */
class WorkflowRunTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private inner class Rig(val car: DemoTransport, profile: VehicleProfile = Vehicles.GenesisBK2, link: Transport = car) {
        val log = SessionLogger(Files.createTempDirectory("wf").toFile(), profile.id)
        val session = ElmSession(scope, log)
        val obd = ObdService(session, log, profile)

        init { runBlocking { session.connect(link, profile) } }

        /** Runs [w]; [tap] answers each new title that shows a button. Returns the findings and the number of taps. */
        fun run(w: Workflow, scale: Double = 0.05, person: Boolean = true, seen: MutableSet<String> = mutableSetOf(), tap: (StepView) -> UserAction? = { null }): Pair<List<Finding>, Int> = runBlocking {
            w.timeScale = scale
            w.start(scope)
            val driver = if (person) scope.launch { DemoPerson(car).follow(w) } else null
            var taps = 0
            var answered: String? = null
            withTimeout(60_000) {
                while (!w.state.value.done) {
                    val st = w.state.value.step
                    if (st != null) seen += listOfNotNull(st.title, st.text, st.big) + st.readouts.map { "${it.label}: ${it.value}" } + st.checks.map { it.text } + w.state.value.results.values
                    if (st != null && st.title != answered && (st.primary != null || st.secondary != null)) {
                        tap(st)?.let { answered = st.title; taps++; w.act(it) }
                    }
                    delay(5)
                }
            }
            driver?.cancel()
            (w.state.value.findings ?: error(w.state.value.error ?: "no findings")) to taps
        }
    }

    private fun titles(f: List<Finding>) = f.joinToString("\n") { "${it.severity} ${it.title}" }

    /** All of them with US units: whatever a step or a result says, no metric unit is left. */
    @Test fun usUnits() {
        val seen = mutableSetOf<String>()
        try {
            Units.current = Units.US
            val wheels = { r: Rig -> WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 300) }
            val abs = object : AbsAccess {
                override suspend fun read() = listOf("C1207" to "Active")
                override suspend fun clear() = true
            }
            val tests = listOf<Pair<Double, (Rig) -> Workflow>>(
                0.05 to { r -> BatteryWorkflow(r.obd) }, 0.05 to { r -> FuelTrimWorkflow(r.obd) }, 0.1 to { r -> CatalystWorkflow(r.obd) }, 0.05 to { r -> SensorSanityWorkflow(r.obd) },
                0.01 to { r -> WarmUpWorkflow(r.obd) }, 0.1 to { r -> TurboPullWorkflow(r.obd, Vehicles.GenesisBK2) }, 0.0005 to { r -> WheelSensorWorkflow(wheels(r), abs) },
            )
            for ((scale, make) in tests) {
                val r = Rig(DemoTransport(responseDelayMs = 3))
                val (f, _) = r.run(make(r), scale, seen = seen) { if (it.primary != null) UserAction.PRIMARY else null }
                f.forEach { seen += listOf(it.title, it.detail, it.text()) }
            }
        } finally {
            Units.current = Units.METRIC
        }
        for (t in listOf("Goes on by itself at 176 °F.", "Ends by itself at 190 °F, or after 25 minutes.", "Drive at 60–75 mph where legal")) assertTrue("$t\n$seen", t in seen)
        val left = seen.filter { METRIC_UNIT.containsMatchIn(it) }
        assertTrue("still metric:\n" + left.joinToString("\n"), left.isEmpty())
    }

    /** What each test hands to the car's history on the demo car: numbers that belong to what its result says. */
    @Test fun numbersForTheHistory() {
        fun values(scale: Double, make: (Rig) -> Workflow): Map<Measure, Double> {
            val r = Rig(DemoTransport(responseDelayMs = 3))
            val w = make(r)
            r.run(w, scale) { if (it.primary != null) UserAction.PRIMARY else null }
            return w.state.value.values.also { v -> println("KEPT ${w.title}: " + v.entries.joinToString { (m, x) -> "${m.title} ${m.text(x)}" }) }
        }
        val battery = values(0.05) { BatteryWorkflow(it.obd) }
        assertEquals(setOf(Measure.BATTERY_REST, Measure.BATTERY_CRANK, Measure.CHARGE_IDLE, Measure.CHARGE_LOADS), battery.keys)
        assertEquals(12.5, battery.getValue(Measure.BATTERY_REST), 0.05)
        assertEquals(10.2, battery.getValue(Measure.BATTERY_CRANK), 0.05)
        val trims = values(0.05) { FuelTrimWorkflow(it.obd) }
        assertTrue("$trims", trims.getValue(Measure.TRIM_IDLE) > trims.getValue(Measure.TRIM_2500))
        assertEquals(setOf(Measure.MAP_BARO, Measure.THROTTLE_REST), values(0.05) { SensorSanityWorkflow(it.obd) }.keys)
        // Ten times as fast the demo's sensors are read too slowly for a number (CatalystTest has them).
        assertTrue(values(0.1) { CatalystWorkflow(it.obd) }.keys.all { it == Measure.CAT_SHARE || it == Measure.CAT_CHANGES })
        assertEquals(setOf(Measure.WARM_MINUTES), values(0.01) { WarmUpWorkflow(it.obd) }.keys)
        val pull = values(0.1) { TurboPullWorkflow(it.obd, Vehicles.GenesisBK2) }
        assertTrue("$pull", pull.getValue(Measure.BOOST) in 0.5..2.0 && pull.getValue(Measure.BOOST_RPM) > 1500)
    }

    @Test fun batteryNeedsOneTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val w = BatteryWorkflow(r.obd)
        val (f, taps) = r.run(w) { if (it.primary == "Loads are on") UserAction.PRIMARY else null }
        assertEquals(1, taps)
        assertEquals("Battery and charging are fine", f.first().title)
        assertTrue(titles(f), f.any { it.title.startsWith("Resting 12.50 V") })
        assertTrue(titles(f), f.any { it.title.startsWith("Cranking minimum 10.20 V") })
        assertTrue(titles(f), f.any { it.title.startsWith("Charging 14.2") })
        assertTrue(titles(f), f.any { it.title == "Charging 13.90 V with loads on" })
        assertEquals(setOf(0, 1, 2, 3), w.state.value.results.keys)
        assertEquals("the adapter is in order afterwards", 800.0, runBlocking { r.obd.readLive(listOf(0x0C)) }[0x0C]!!.value, 0.0)
    }

    /** With the engine running and nobody to stop it, Skip leaves out what cannot be measured, and the result says so. */
    /** As on the real car: the adapter said 11.2 V, the engine computer 11.93 V. */
    @Test fun batteryWithAnAdapterThatReadsTooLow() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        r.car.demoAdapterHigh = -0.7
        val (f, _) = r.run(BatteryWorkflow(r.obd), scale = 0.1) { if (it.primary != null) UserAction.PRIMARY else null }
        assertEquals(titles(f), "Battery and charging are fine", f.first().title)
        assertTrue(titles(f), f.any { it.title == "The adapter reads 0.7 V too low: corrected" })
        assertTrue(titles(f), f.any { it.title.startsWith("Resting 12.5") || it.title.startsWith("Resting 12.4") })
    }

    @Test fun batteryWithAnAdapterThatReadsTooHigh() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        r.car.demoAdapterHigh = 0.8
        val (f, _) = r.run(BatteryWorkflow(r.obd), scale = 0.1) { if (it.primary != null) UserAction.PRIMARY else null }
        assertTrue(titles(f), f.any { it.severity == Severity.WARN && it.title == "The adapter and the engine computer differ by 0.8 V" })
    }

    @Test fun batteryWithTheEngineRunning() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, _) = r.run(BatteryWorkflow(r.obd), person = false) { UserAction.SECONDARY }
        assertTrue(titles(f), f.any { it.title == "Resting and cranking not measured" })
        assertTrue(titles(f), f.none { it.title.startsWith("Resting 1") || it.title.startsWith("Cranking") })
    }

    /** Some cars switch the socket off while cranking: say so, and keep what was measured. */
    @Test fun batteryWhenTheAdapterDiesWhileCranking() {
        val car = DemoTransport(responseDelayMs = 3)
        val r = Rig(car)
        val w = BatteryWorkflow(r.obd)
        scope.launch {
            while (w.state.value.step?.ask != Ask.CRANK) delay(1)
            car.close()
        }
        val (f, _) = r.run(w)
        assertTrue(titles(f), f.any { it.title == "The adapter lost its connection while cranking" })
        assertTrue(titles(f), f.any { it.title.startsWith("Resting") })
    }

    @Test fun fuelTrimsNeedNoTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(FuelTrimWorkflow(r.obd))
        assertEquals(0, taps)
        assertTrue(titles(f), f.first().title.startsWith("Lean at idle, better at 2,500 rpm"))
        assertTrue(titles(f), f.any { it.title.startsWith("2,500 rpm:") })
    }

    @Test fun catalystAndSensorsNeedNoTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3, faults = true))
        val w = CatalystWorkflow(r.obd)
        val (f, taps) = r.run(w, scale = 0.1)
        assertEquals(0, taps)
        // The demo's rear heater fails the ECU's own test, and the catalyst is close to its limit there; its rear sensor is calm.
        assertEquals(titles(f), "The ECU's own test failed: O2 sensor heater B1S2", f.first().title)
        for (t in listOf("The ECU's own test is close to its limit: Catalyst bank 1", "The catalyst works", "The rear sensor works", "The front sensor works")) {
            assertTrue("$t\n${titles(f)}", f.any { it.title.startsWith(t) })
        }
        assertEquals("3 of 3", w.state.value.results[2])
    }

    /** Someone who only holds the revs gets a result that says what was left out. */
    @Test fun catalystWithoutTheThrottlePresses() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(CatalystWorkflow(r.obd), scale = 0.1) { if (it.title.startsWith("Press the throttle")) UserAction.SECONDARY else null }
        assertEquals(1, taps)
        assertTrue(titles(f), f.first { it.title.startsWith("The catalyst works") }.detail.contains("was not checked"))
    }

    @Test fun misfireStaysAfterTheCoilSwap() {
        val r = Rig(DemoTransport(responseDelayMs = 3, faults = true))
        var cleared = 0
        val w = MisfireWorkflow(r.obd, Vehicles.GenesisBK2.cylinders) { cleared++; r.obd.clearCodes() }
        val (f, taps) = r.run(w) { if (it.primary != null) UserAction.PRIMARY else null }
        assertEquals("the clear is the only tap", 1 to 1, taps to cleared)
        // The demo's cylinder 1 problem is not the coil: it stays after the swap.
        assertTrue(titles(f), f.first().title.contains("stayed on #1"))
        // Only the engine's 4 cylinders are listed (the demo ECU also reports a slot for #5).
        assertTrue(f.none { it.title.contains("#5") })
    }

    @Test fun sensorsWaitForTheEngineToStop() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(SensorSanityWorkflow(r.obd))
        assertEquals(0, taps)
        assertEquals("The sensors agree", f.first().title)
        assertTrue(titles(f), f.any { it.title.startsWith("MAP 101 kPa matches") } && f.any { it.title == "Temperature sensors agree" })
    }

    @Test fun warmUpEndsByItself() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(WarmUpWorkflow(r.obd))
        assertEquals(0, taps)
        assertTrue(titles(f), f.any { it.title.startsWith("Reached 80 °C") })
    }

    @Test fun warmUpRefusesAWarmEngine() {
        val car = DemoTransport(responseDelayMs = 3)
        car.demoPids = mapOf(0x05 to listOf(112)) // 72 °C
        val r = Rig(car)
        val (f, _) = r.run(WarmUpWorkflow(r.obd), person = false)
        assertEquals("The engine is already warm: 72 °C", f.single().title)
    }

    @Test fun turboPullIsStartedAndEndedByTheFoot() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(TurboPullWorkflow(r.obd, Vehicles.GenesisBK2), scale = 0.3)
        assertEquals(0, taps)
        assertTrue(titles(f), f.first().let { it.severity == Severity.OK && it.title.startsWith("Peak boost 0.99 bar") })
        assertTrue(titles(f), f.any { it.title.startsWith("Mixture rich under boost") })
    }

    @Test fun readinessEndsWithWhatIsLeft() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, _) = r.run(ReadinessDriveWorkflow(r.obd), scale = 0.001) { UserAction.SECONDARY }
        assertTrue(titles(f), f.any { it.title == "Evaporative system still incomplete" })
    }

    private fun abs(r: Rig, onClear: () -> Unit = {}) = object : AbsAccess {
        private val client = ModuleClient(r.session, r.log, Vehicles.GenesisBK2)
        override suspend fun read() = client.readCodes("7D1", "7D9", "abs").takeIf { it.ok }?.codes?.map { it.code to it.chips.joinToString() }
        override suspend fun clear(): Boolean { onClear(); return client.clearCodes("7D1", "7D9", "abs").ok }
    }

    @Test fun wheelSensorDriveWithoutFault() {
        val r = Rig(DemoTransport(responseDelayMs = 3, speedKmh = 110.0, faults = true))
        val wheels = WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 700)
        var cleared = 0
        val w = WheelSensorWorkflow(wheels, abs(r) { cleared++ })
        w.ticked = setOf(2)
        val (f, taps) = r.run(w, scale = 0.0008) { if (it.primary != null) UserAction.PRIMARY else null }
        assertEquals("inspection and clearing in one tap; the drive ends by itself or with Finish", 1 to 1, taps to cleared)
        assertTrue(titles(f), f.any { it.title == "No fault, but not proven fixed" })
        assertTrue(titles(f), f.any { it.title == "Inspection: Connector and wiring" })
        assertTrue(!wheels.isRunning)
    }

    /** Runs the wheel test on the highway; [during] happens once frames came in. The ABS answers [after] at the end. */
    private fun highway(after: List<Pair<String, String>>?, clears: Boolean = true, scale: Double = 0.0008, during: suspend (FaultyMonitor) -> Unit): List<Finding> {
        val car = DemoTransport(responseDelayMs = 3, speedKmh = 110.0)
        val link = FaultyMonitor(car)
        val r = Rig(car, link = link)
        val wheels = WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 300)
        var reads = 0
        val abs = object : AbsAccess {
            override suspend fun read() = if (reads++ == 0) listOf("C1207" to "Stored") else after
            override suspend fun clear() = clears
        }
        val w = WheelSensorWorkflow(wheels, abs)
        val trouble = scope.launch {
            while ((wheels.state.value.report?.frames ?: 0) < 40) delay(5)
            during(link)
        }
        return r.run(w, scale = scale) { if (it.primary != null) UserAction.PRIMARY else null }.first.also { trouble.cancel() }
    }

    /** In the car the recording ended after 59 s, and the test went on for three minutes without it. */
    @Test fun wheelSensorTestEndsWithItsRecording() {
        val f = highway(after = emptyList(), scale = 1.0) { it.drop() }
        assertTrue(titles(f), f.any { it.severity == Severity.WARN && it.title == "The recording ended by itself" })
        assertTrue(titles(f), f.none { it.severity == Severity.OK })
        assertEquals("only what was recorded", true, f.single { it.title.endsWith(" recorded") }.title.removeSuffix(" s recorded").toInt() in 0..5)
    }

    @Test fun aCodeThatCameBackCountsWithoutTheMoment() {
        val f = highway(after = listOf("C1207" to "Active")) { }
        assertEquals(titles(f), "The fault came back: C1207 is stored again", f.first().title)
        assertEquals("told once", 1, f.count { "C1207" in it.title })
    }

    /** Not cleared before: it may be the old one. */
    @Test fun anOldCodeIsNoNewFault() {
        val f = highway(after = listOf("C1207" to "Stored"), clears = false) { }
        assertTrue(titles(f), f.none { it.severity == Severity.BAD } && f.any { it.title == "ABS code C1207" })
    }

    @Test fun unreadCodesAreNotClean() {
        val f = highway(after = null) { }
        assertTrue(titles(f), f.any { it.severity == Severity.WARN && "The ABS codes could not be read" in it.detail })
    }

    @Test fun cancellingStopsTheWheelMonitor() = runBlocking {
        val r = Rig(DemoTransport(responseDelayMs = 3, speedKmh = 110.0))
        val wheels = WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 300)
        val w = WheelSensorWorkflow(wheels, abs(r))
        w.start(scope)
        withTimeout(20_000) {
            while (w.state.value.step?.secondary == null) delay(5)
            w.act(UserAction.SECONDARY)
            while (!wheels.isRunning) delay(5)
            w.cancel()
            while (wheels.isRunning) delay(5)
        }
    }
}
