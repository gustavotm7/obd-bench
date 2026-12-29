package io.github.gustavotm7.obd.ui

import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.workflows.WheelDriveAnalysis
import io.github.gustavotm7.obd.workflows.WheelDrive
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.activity.compose.setContent
import kotlinx.coroutines.runBlocking
import io.github.gustavotm7.obd.workflows.Severity
import io.github.gustavotm7.obd.history.Run
import io.github.gustavotm7.obd.history.Measure
import io.github.gustavotm7.obd.history.CarHistory
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasSetTextAction
import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.LogReader
import android.content.Intent
import io.github.gustavotm7.obd.wheels.Setup
import io.github.gustavotm7.obd.report.InspectionReport
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.wheels.Recorded
import java.io.File
import org.robolectric.Shadows.shadowOf
import android.content.Context
import io.github.gustavotm7.obd.ObdApp
import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app as it is installed for the Genesis Coupe: its own profile, with the wheel and turbo tools. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = GenesisProfileTest.App::class, qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GenesisProfileTest : ScreenRig() {
    class App : ObdApp() {
        override fun onCreate() {
            val prefs = getSharedPreferences("obd", Context.MODE_PRIVATE)
            prefs.edit().putString("vehicle", Vehicles.GenesisBK2.id).commit()
            super.onCreate()
            prefs.edit().remove("vehicle").commit() // the storage may be shared with the next test class
        }
    }

    @Test fun carAndTools() {
        connected()
        shows("2014 Genesis Coupe 2.0T (BK2)")
        assertFalse("the profile is in use already", has("has its own profile"))
        shows("P0301")
        shows("C1513")
        shot("g-car")
        tap("Tools")
        for (t in listOf("Wheel sensor", "Wheel speeds", "Turbo pull")) shows(t)
        shot("g-tools")
    }

    /** The ABS alone, by its known address, on a car that was not scanned yet. */
    @Test fun onlyTheAbs() {
        vm.diag.autoScan.set(false)
        vm.connection.connectDemo()
        rule.waitUntil(20_000) { vm.diag.scan.value.let { it.vin != null && it.busy == null } }
        rule.waitForIdle()
        tap("ABS / ESC")
        tap("Scan ABS / ESC")
        rule.waitUntil(20_000) { idle() }
        rule.waitForIdle()
        shows("C1513")
        assertEquals(listOf("7D1"), vm.diag.scan.value.modules.map { it.req })
    }

    /** Before and after a repair, from two logs on the phone; and what is shared does not hold the VIN. */
    @Test fun compareTwoLogsAndShareWithoutTheVin() {
        connected()
        val city = File(vm.logDir, "OBD_GenesisBK2_20261218_170000.csv").apply {
            writeText((listOf(SessionLogger.HEADER) + Recorded.drive("genesis_4b1_city_clean.csv").frames.map { SessionLogger.formatRow(it.tMs, "CAN", "4B1", "frame", it.raw, "", "") }).joinToString("\n", postfix = "\n"))
        }
        val night = File(vm.logDir, "OBD_GenesisBK2_20261222_232630.csv").apply { writeText(Recorded.text("genesis_20261222_232630.csv.gz")) }
        tap("Logs")
        // Analyse, Compare, and the other log: three taps.
        rule.runOnUiThread { vm.logAnalysis.analyse(night) }
        rule.waitUntil(30_000) { vm.logAnalysis.state.value.let { !it.busy && it.log != null } }
        rule.waitForIdle()
        shows("The RL ring has an uneven gap")
        shot("w-analysed")
        tap("Compare")
        rule.waitUntil(20_000) { vm.logAnalysis.state.value.files != null }
        rule.waitForIdle()
        shot("w-choose")
        tap(city.nameWithoutExtension)
        rule.waitUntil(30_000) { vm.logAnalysis.state.value.comparison != null }
        rule.waitForIdle()
        // What was fitted, noted later: it is written into that log, and stands first in the comparison.
        shows("Setup: sensor, spacer, air gap, ring?")
        rule.runOnUiThread { vm.logAnalysis.noteSetup(vm.logAnalysis.state.value.other!!.drive, Setup("old", 0.0)) }
        rule.waitForIdle()
        shows("sensor: old · no spacer · air gap not measured")
        rule.waitUntil(10_000) { LogReader.readDrives(city.readLines().asSequence()).single().setup == Setup("old", 0.0) }
        assertEquals("none" to "1.6 mm", vm.logAnalysis.state.value.comparison!!.rows.first { it.what == "Spacer" }.let { it.before to it.after })
        assertTrue("not that of the next drives", vm.setup.value.isEmpty)
        shot("w-compared")
        shows("6 RL fault(s) in the later drive, 0 in the earlier one.")
        shows("already latched")
        // Back leads to the drive, then to the logs.
        tap("‹ Back")
        shows("Recorded drive")

        // Shared: the text, and a log of this drive alone.
        val shared = File(rule.activity.cacheDir, "shared").apply { deleteRecursively() }
        tap("Share")
        fun sent(): Intent? = shadowOf(rule.activity).peekNextStartedActivity()
        rule.waitUntil(30_000) { sent() != null }
        val sent = shadowOf(rule.activity).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertTrue("6 fault(s)" in sent.getStringExtra(Intent.EXTRA_TEXT)!!)
        val part = shared.listFiles().orEmpty().single()
        assertTrue(part.name, part.name.startsWith("OBD_GenesisBK2_20261223_") || part.name.startsWith("OBD_GenesisBK2_20261222_"))
        assertEquals(68304 to 1.6, LogReader.readDrives(part.readLines().asSequence()).single().let { it.frames.size to it.setup.spacerMm })
        tap("‹ Logs")
        shows("This session")

        val vin = DemoCar.GENESIS.vin
        shared.deleteRecursively()
        vm.logger.flush()
        assertTrue("the log on the phone keeps it", vin in vm.logger.file.readText())
        rule.runOnUiThread { shareLog(rule.activity, vm.logger.file) }
        rule.waitUntil(20_000) { shared.listFiles().orEmpty().any { it.length() > 0 } && shadowOf(rule.activity).peekNextStartedActivity() != null }
        val copy = File(shared, vm.logger.file.name).readText()
        assertTrue("VIN_REMOVED" in copy && vin !in copy && vin.map { "%02X".format(it.code) }.takeLast(7).joinToString(" ") !in copy)

        tap("Car")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        shows("Shared without the VIN")
        shot("w-report")
        assertFalse(vin in InspectionReport.text(vm.reports.report()))
        tap("Shared without the VIN · put it in")
        assertTrue(vin in InspectionReport.text(vm.reports.report()))
        tap("Shared with the VIN · leave it out")
        listOf(city, night).forEach { it.delete() }
    }

    /** The app was open since before the repair: both drives are in one log, and stand side by side after three taps. */
    @Test fun beforeAndAfterInTheSameLog() {
        connected()
        val one = Recorded.drive("genesis_4b1_city_clean.csv")
        fun rows(shift: Long, s: Setup, change: (IntArray) -> Unit) =
            listOf(SessionLogger.formatRow(one.startMs + shift - 100, "SYS", "4B1", "wheel_monitor_start", "", "2.0", "m")) + s.rows(one.startMs + shift - 100) +
                one.frames.map { f -> SessionLogger.formatRow(f.tMs + shift, "CAN", "4B1", "frame", RecordedFrame(0, f.data.also(change)).raw, "", "") }
        val log = File(vm.logDir, "OBD_GenesisBK2_20261218_170000.csv")
        val repaired = rows(26 * 3600_000L, Setup("new", 0.0, 1.0, "new axle")) { it[2] = it[3]; it[7] = it.take(4).sum() and 0xFF }
        log.writeText((listOf(SessionLogger.HEADER) + rows(0, Setup("old", 1.6)) {} + repaired).joinToString("\n", postfix = "\n"))
        tap("Logs")
        rule.runOnUiThread { vm.logAnalysis.analyse(log) }
        rule.waitUntil(30_000) { vm.logAnalysis.state.value.let { !it.busy && it.log != null } }
        rule.waitForIdle()
        assertEquals(2, vm.logAnalysis.state.value.log!!.drives.size)
        rule.runOnUiThread { vm.logAnalysis.show(vm.logAnalysis.state.value.log!!, 1) }
        rule.waitForIdle()
        tap("Change")
        shows("Setup at the rear left")
        // The other drive: the fields that were open belong to this one.
        rule.runOnUiThread { vm.logAnalysis.show(vm.logAnalysis.state.value.log!!, 0) }
        rule.waitForIdle()
        assertFalse(has("Setup at the rear left"))
        shows("sensor: old · spacer 1.6 mm")
        shot("w-two-drives")
        tap("Compare")
        shows("In the same log")
        rule.runOnUiThread { vm.logAnalysis.compareWith(1) }
        rule.waitForIdle()
        shows("The RL ring is healthy (before: step of 0.")
        assertEquals("old" to "new", vm.logAnalysis.state.value.comparison!!.rows.first().let { it.before to it.after })
        shot("w-repaired")
        tap("‹ Back")
        tap("‹ Logs")
        log.delete()
    }

    /**
     * A test on three days, a repair, and the test again. Each result stands beside those from before without a tap; what was
     * repaired is noted where it matters, and the history of the car has it all.
     */
    @Test fun theCarsHistory() {
        connected()
        vm.workflows.timeScale = 0.02
        val h = vm.history
        fun test(): Run {
            rule.runOnUiThread { vm.workflows.start(WorkflowId.FUEL_TRIMS) }
            rule.waitUntil(60_000) { vm.workflows.running.value?.run != null }
            rule.waitForIdle()
            return vm.workflows.running.value!!.run!!
        }
        tap("Tools")
        val first = test()
        assertEquals(DemoCar.GENESIS.vin, h.state.value.car)
        shows("Kept as the first numbers of this car")
        // Two weeks ago, in truth: with a leak it was +19 %.
        val day = 24 * 3600_000L
        val sick = listOf(14L, 9L, 5L).mapIndexed { i, ago -> Run(first.timeMs - ago * day, WorkflowId.FUEL_TRIMS, Severity.BAD, "Lean everywhere", mapOf(Measure.TRIM_IDLE to 26.0 + i, Measure.TRIM_2500 to 19.5 - i)) }
        rule.runOnUiThread { sick.forEach(h::add) }
        rule.waitForIdle()
        shows("Usual (3 times)")
        shows("+27.0 %")
        shot("h-result")
        tap("Repaired something since then?")
        rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("intake hose")
        tap("Save")
        shows("Before “intake hose”")
        // Whether it helped is asked where it shows.
        shows("Did “intake hose” fix it?")
        tap("Yes")
        assertEquals(true, h.state.value.history.repairs.single().fixed)
        assertEquals(listOf("intake hose"), h.state.value.history.repairs.map { it.text })
        shot("h-repaired")
        tap("Done")

        tap("Car history")
        shows("4 times")
        shows("intake hose · fixed it")
        shows("Fuel trim at idle")
        shows("intake hose")
        shot("h-history")
        // It is kept: read again from the phone it is the same.
        val kept = h.state.value.history
        assertEquals(kept, CarHistory.decode(rule.activity.getSharedPreferences("obd", Context.MODE_PRIVATE).getString("history_" + DemoCar.GENESIS.vin, null)))
        rule.runOnUiThread { h.remove(kept.runs.first()) }
        rule.waitForIdle()
        shows("3 times")
        // Another car has its own.
        connected(DemoCar.VW_11BIT)
        rule.waitUntil(20_000) { h.state.value.car == DemoCar.VW_11BIT.vin }
        rule.waitForIdle()
        shows("Every guided test keeps its numbers here")
        rule.runOnUiThread { kept.runs.forEach(h::remove) }
        connected()
        rule.waitUntil(20_000) { h.state.value.car == DemoCar.GENESIS.vin }
        rule.runOnUiThread { h.state.value.history.let { x -> x.runs.forEach(h::remove); x.repairs.forEach(h::remove) } }
        vm.workflows.timeScale = 1.0
    }

    /** What the user says about a result, which pages were used and which test was given up: it is in the log, for the improvement of the app. */
    @Test fun whatTheUserSays() {
        connected()
        vm.workflows.timeScale = 0.02
        tap("Tools")
        rule.runOnUiThread { vm.workflows.start(WorkflowId.SENSORS) }
        rule.waitUntil(60_000) { vm.workflows.running.value?.toMs != null }
        rule.waitForIdle()
        shows("Was this result right?")
        shot("i-rate")
        tap("Wrong")
        rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("sensor was unplugged")
        tap("Save")
        shows("Noted: wrong: sensor was unplugged")
        tap("Done")
        // Given up in the middle.
        vm.workflows.timeScale = 1.0
        rule.runOnUiThread { vm.workflows.start(WorkflowId.BATTERY) }
        rule.waitUntil(20_000) { vm.workflows.running.value?.workflow?.state?.value?.step != null }
        tap("✕ Cancel")
        tap("Car history")
        tap("Logs")
        vm.logger.flush()
        val rows = vm.logger.file.readLines().map(LogReader::splitCsv)
        assertEquals("wrong: sensor was unplugged", rows.last { it[3] == "rating" }.let { assertEquals("SENSORS", it[2]); it[5] })
        assertEquals("BATTERY", rows.last { it[3] == "workflow_cancelled" }[2])
        assertTrue(rows.filter { it[3] == "page" }.map { it[5] }.containsAll(listOf("Tools", "Car history", "Logs")))
        // The demo car has nothing to tell.
        rule.waitUntil(20_000) { has("Send for improvement · nothing new") }
        shot("i-logs")
    }

    /** A drive on the wheel speeds page goes into the history as well, once it is long enough to say something. */
    @Test fun aDriveGoesIntoTheHistory() {
        connected()
        val h = vm.history
        rule.runOnUiThread { h.recordingBegins() }
        val drive = Recorded.analyse("genesis_20261226_180853.csv.gz").report
        val run = runBlocking { h.ended(drive) }!!
        assertEquals(WorkflowId.WHEEL_SENSOR, run.test)
        assertEquals("No fault this drive, but the RL ring has an uneven gap. Not fixed", run.title)
        assertEquals(0.78, run.values.getValue(Measure.RING_RL), 0.03)
        assertEquals(1.0, run.values.getValue(Measure.LEFT_RIGHT), 0.002)
        val short = runBlocking { h.ended(drive.copy(rings = null, distanceKm = 0.1)) }
        assertEquals("a car that was only moved", null, short)
        rule.runOnUiThread { h.remove(run) }
    }

    /** Share at the end of a guided test: the result, and what was logged for it. */
    @Test fun aTestIsSharedWithItsData() {
        connected()
        vm.workflows.timeScale = 0.02
        rule.runOnUiThread { vm.workflows.start(WorkflowId.SENSORS) }
        tap("Tools")
        rule.waitUntil(60_000) { vm.workflows.running.value?.toMs != null }
        rule.waitForIdle()
        val shared = File(rule.activity.cacheDir, "shared").apply { deleteRecursively() }
        tap("Share")
        rule.waitUntil(20_000) { shadowOf(rule.activity).peekNextStartedActivity() != null }
        val sent = shadowOf(rule.activity).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        val file = shared.listFiles().orEmpty().single()
        val rows = file.readLines()
        println("SHARED ${file.name}, ${rows.size} rows of ${vm.logger.file.readLines().size}")
        assertTrue(file.name, file.name.endsWith("_Sensors.csv"))
        assertTrue(rows.count { ",ELM," in it } > 3)
        val start = rows.indexOfFirst { ",workflow_start," in it }
        assertTrue("$start", start in 2..6 && rows.drop(1).take(start - 1).all { ",SYS," in it })
        val result = vm.workflows.running.value!!.workflow.state.value.findings!!
        assertEquals(result.size, rows.count { ",REPORT," in it && "workflow " in it })
        assertTrue(result.first().title in sent.getStringExtra(Intent.EXTRA_TEXT)!!)
        assertTrue(DemoCar.GENESIS.vin !in file.readText())
        tap("Done")
        vm.workflows.timeScale = 1.0
    }

    /** The tyres by the car's own speed, on the page and in small steps. */
    @Test fun calibrateByTheCarsOwnSpeed() {
        vm.connection.connectDemo()
        rule.waitUntil(60_000) { idle() }
        tap("Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        tap("Calibrate")
        tap("Read the car's speed")
        rule.waitUntil(20_000) { vm.wheels.state.value.carKmh != null }
        rule.waitForIdle()
        shot("w-calibrate")
        shows("Car ")
        tap("Stop reading")
        assertFalse(vm.wheels.state.value.calibrating)
    }

    /** Wheel speeds run while their page is open, and end with it: running on unseen, they would slow down everything else. */
    @Test fun wheelSpeedsStartAndStopByThemselves() {
        connected()
        tap("Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        rule.waitForIdle()
        shot("g-wheels")
        assertFalse("nothing was driven", vm.wheels.recordsDrive)
        tap("Live")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
        rule.waitUntil(20_000) { vm.live.state.value.hz > 5 }

        // The page is still open there, so it starts over. Also when it was closed only a moment ago.
        tap("Tools")
        rule.waitUntil(20_000) { vm.wheels.isRunning }
        tap("‹ Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.let { it.running && !it.stopping && it.speeds != null } }
        tap("‹ Tools")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
    }

    /** A drive that is being recorded goes on, whatever else is looked at, and stays on the page when it ends. */
    @Test fun aRecordedDriveIsNotLost() {
        connected()
        tap("Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        (vm.connection.demo ?: error("no demo car")).demoSpeed = 240.0
        rule.waitUntil(40_000) { vm.wheels.recordsDrive } // half a kilometre
        tap("Live")
        rule.waitUntil(20_000) { vm.live.state.value.values.isNotEmpty() }
        rule.waitForIdle()
        shows("shared with Wheel speeds")
        assertTrue(vm.wheels.isRunning)
        tap("Tools")
        tap("‹ Tools")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
        val km = vm.wheels.state.value.report!!.distanceKm
        tap("Wheel speeds")
        shows("Start")
        assertFalse(vm.wheels.isRunning)
        assertEquals(km, vm.wheels.state.value.report!!.distanceKm, 0.0)
    }

    /** The real fault of 28 December: what it is, the numbers behind it, what to check and which part, on one screen. */
    @Test fun theResultOfARealFault() {
        val r = Recorded.analyse("genesis_20261228_174721.csv.gz").report
        val f = WheelDriveAnalysis.evaluate(
            WheelDrive(r.faults, r.fastKm, r.recordedS, rlRr = r.rlRrStraight, tooShort = r.tooShort(), ringResult = r.ringResult(), ring = r.ring(RL), cleared = true, codes = listOf("C1207" to "Status F8")),
        )
        println(f.joinToString("\n") { it.text() })
        rule.runOnUiThread { rule.activity.setContent { ObdTheme { Column(Modifier.background(Palette.bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Results(f) {} } } } }
        rule.waitForIdle()
        for (t in listOf("RL fault reproduced at 52 km/h; the RL ring has an uneven gap", "Tone ring cracked", "Rear left axle shaft with ring: 49600-2M400 (manual)", "Verify")) rule.onNodeWithText(t, substring = true).assertIsDisplayed()
        shot("w-real-fault")
    }

    /** C1207: the checklist, clearing and the drive are 3 taps from the car page, and Finish. */
    @Test fun wheelSensorTest() {
        connected()
        vm.workflows.timeScale = 0.001
        path.clear()
        tap("Tools")
        tap("Wheel sensor")
        rule.waitUntil(20_000) { has("C1513") } // the ABS codes, read again when the test starts
        shot("g-wheel-sensor")
        tap("Clear codes, drive")
        rule.waitUntil(20_000) { vm.workflows.running.value?.workflow?.state?.value?.let { it.done || it.step?.secondary == "Finish" } == true }
        rule.waitForIdle()
        assertEquals(path.joinToString(" → "), 3, path.size)
        if (has("Finish")) tap("Finish")
        rule.waitUntil(20_000) { vm.workflows.running.value?.workflow?.state?.value?.done == true }
        rule.waitForIdle()
        shows("Done")
        assertEquals("the car page knows what was cleared", listOf("7D1"), vm.diag.scan.value.cleared!!.entries.map { it.key })
    }
}
