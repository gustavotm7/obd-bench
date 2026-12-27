package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase 1 acceptance: the real logs in /testdata (recorded on the car with the web tool) must give
 * the results in testdata/README.md. See [Dec22Test] for the logs of this app.
 */
class FixtureAcceptanceTest {
    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "testdata/fixtures/$name")
            if (f.exists()) return f
            dir = dir.parentFile
        }
        error("testdata/fixtures/$name not found")
    }

    private val cfg = Vehicles.GenesisBK2.wheels!!

    /** Code clears from the ABS events file, so resumes are credited to them. */
    private fun clearTimes(): List<Long> = fixture("genesis_highway_abs_events.csv").readLines().drop(1)
        .map { it.split(",") }.filter { it.size >= 3 && it[1] == "ABS" && it[2] == "clear" }.map { it[0].toLong() }

    private fun summary(r: DriveReport) = r.toText()

    @Test fun decodesTheFixtureFormat() {
        val f = LogReader.readFrames(fixture("genesis_4b1_highway_faults.csv").readText())
        assertEquals(4968, f.size)
        assertEquals(listOf(0x25, 0x80, 0x18, 0x81, 0, 0, 0, 0x3E), f[0].data.toList())
        assertEquals(15000, LogReader.readFrames(fixture("genesis_4b1_city_clean.csv").readText()).size)
    }

    @Test fun highwayHasThreeRlOnsets() {
        val frames = LogReader.readFrames(fixture("genesis_4b1_highway_faults.csv").readText())
        val res = LogAnalysis.analyse(frames, cfg, 2.0, clearTimes())
        val r = res.report
        println(summary(r))
        res.events.forEach { println("EVENT ${it.type} ${it.message}") }

        // 3 RL fault onsets, nothing on the other wheels.
        assertEquals(summary(r), 3, r.faults.size)
        assertTrue(r.faults.all { it.wheel == RL })
        val speeds = r.faults.map { it.speedKmh!! }
        // Pulses per frame × 50: 26, 30 and 26.5 of them just before, on every wheel (testdata/README.md).
        listOf(100.7, 116.0, 102.8).zip(speeds).forEach { (want, got) -> assertEquals(summary(r), want, got, 1.0) }
        // RL matched RR right up to each fault.
        r.faults.forEach { assertEquals(1.0, it.ratioBefore!!, 0.02) }
        // About 29 s latched in total, reported as latched, not as dropouts or stalls.
        assertEquals(summary(r), 29.0, r.latchedS[RL], 2.0)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.deviations)
        assertEquals(summary(r), 1.0, r.rlRrStraight!!, 0.001)
        assertEquals(summary(r), 0.999, r.flFrStraight!!, 0.0015)
        // By the arrival times it would be 126: they are uneven over Bluetooth.
        assertEquals(117.1, r.maxKmh, 1.0)
        assertEquals(3, res.events.count { it.type == EventType.FAULT_ONSET })
    }

    @Test fun cityHasNoFaults() {
        val frames = LogReader.readFrames(fixture("genesis_4b1_city_clean.csv").readText())
        val res = LogAnalysis.analyse(frames, cfg, 2.0)
        val r = res.report
        println(summary(r))
        res.events.forEach { println("EVENT ${it.type} ${it.message}") }
        assertEquals(summary(r), 0, r.faults.size)
        assertEquals(0.0, r.latchedS[RL], 0.0)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.deviations)
        assertEquals(summary(r), 0.9997, r.rlRrStraight!!, 0.0015)
        assertEquals(summary(r), 0.999, r.flFrStraight!!, 0.0015)
        assertEquals(85.0, r.maxKmh, 2.0)
    }
}
