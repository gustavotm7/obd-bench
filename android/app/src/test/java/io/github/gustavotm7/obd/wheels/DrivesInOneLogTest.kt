package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.RecordedDrive
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One log lasts as long as the app does, for days perhaps. What was recorded in it before a repair and after it must
 * not be judged as one drive.
 */
class DrivesInOneLogTest {
    private val cfg = Vehicles.GenesisBK2.wheels!!
    private val hour = 3600_000L
    private val old = Setup("new", 1.6, null, "suspected cracked")
    private val repaired = Setup("new", 0.0, 1.0, "new axle")

    /** Writes a session log like the app does. */
    private class Log {
        val lines = mutableListOf(SessionLogger.HEADER)
        fun row(t: Long, source: String, name: String, value: String = "", id: String = "") { lines += SessionLogger.formatRow(t, source, id, name, "", value, "") }
        fun start(t: Long, s: Setup = Setup()) { row(t, Source.SYS, "wheel_monitor_start", id = "4B1"); note(t, s.takeIf { !it.isEmpty }) }
        fun stop(t: Long) = row(t, Source.SYS, "wheel_monitor_stop")
        fun note(t: Long, s: Setup?, drive: Long? = null) { s?.let { lines += it.rows(t, drive) } }
        fun frames(from: Long, seconds: Int) = repeat(seconds * 50) { frame(from + it * 20L, intArrayOf(it % 255, it % 255, it % 255, it % 255, 0, 0, 0, 4 * (it % 255) and 0xFF)) }
        fun frame(t: Long, d: IntArray) { lines += SessionLogger.formatRow(t, Source.CAN, "4B1", "frame", d.joinToString(" ") { "%02X".format(it) }, "", "") }
        fun drives() = LogReader.readDrives(lines.asSequence(), absRequest = "7D1")
    }

    private fun RecordedDrive.report() = LogAnalysis.analyse(this, cfg, 2.0).report

    @Test fun beforeAndAfterTheRepair() {
        val drive = Recorded.drive("genesis_20261222_123527.csv.gz")
        val log = Log()
        log.start(drive.startMs - 500, old)
        drive.frames.forEach { log.frame(it.tMs, it.data) }
        log.stop(drive.endMs + 500)
        // Three hours later the same way with a good ring: the rear left wheel counts like the rear right one.
        val later = 3 * hour
        log.row(drive.startMs + later - 5000, Source.DIAG, "kwp_clear", "Codes cleared", "7D1")
        log.start(drive.startMs + later - 500, repaired)
        drive.frames.forEach { f -> log.frame(f.tMs + later, f.data.also { it[RL] = it[RR]; it[7] = it.take(4).sum() and 0xFF }) }
        log.stop(drive.endMs + later + 500)

        val all = LogReader.readFrames(log.lines.joinToString("\n"))
        val mixed = LogAnalysis.analyse(all, cfg, 2.0).report
        println("MIXED ${mixed.ringState(RL)}: ${mixed.verdict()}")

        val (before, after) = log.drives().also { assertEquals(2, it.size) }
        assertEquals(drive.frames.size to drive.frames.size, before.frames.size to after.frames.size)
        assertEquals(old to repaired, before.setup to after.setup)
        assertEquals("cleared before it, and it does not count for the first", listOf(0, 1), listOf(before, after).map { it.clears.size })
        val c = DriveComparison(after.report(), before.report(), after.setup, before.setup)
        println("APART ${c.toText()}")
        assertEquals(RingProfile.Shape.STEP to RingProfile.Shape.FLAT, c.before.ring(RL)!!.shape to c.after.ring(RL)!!.shape)
        assertEquals(c.verdict, DriveComparison.Outcome.RING_GOOD, c.outcome)
        assertEquals("2 at 97, 107 km/h" to "0", c.rows.first { it.what == "RL faults" }.let { it.before to it.after })
        assertTrue(c.after.missedS < 60 && c.before.missedS < 60)
    }

    /** Stopped and started again on the way, for the guided test or after a code clear: one drive. */
    @Test fun shortStopsAreOneDrive() {
        val log = Log()
        for (n in 0..2) { log.start(n * 60_000L, old); log.frames(n * 60_000L + 100, 30); log.stop(n * 60_000L + 31_000) }
        assertEquals(4500, log.drives().single().frames.size)
        // Something else was fitted: two drives, however short the time.
        log.start(180_000, repaired); log.frames(180_100, 30)
        assertEquals(listOf(old, repaired), log.drives().map { it.setup })
    }

    /** The recording goes on for hours beside a car that stands. */
    @Test fun aLongStandstillEndsADrive() {
        val log = Log()
        log.start(0, old); log.frames(100, 30); log.frames(2 * hour, 30)
        val d = log.drives()
        assertEquals(listOf(1500, 1500), d.map { it.frames.size })
        assertEquals("nothing else was noted", listOf(old, old), d.map { it.setup })
        assertEquals(0.0, d[1].report().missedS, 0.1)
    }

    @Test fun aNoteBelongsToTheRightDrive() {
        // While it records: this one.
        val log = Log()
        log.start(0); log.frames(100, 30); log.note(10_000, old); log.stop(31_000)
        assertEquals(old, log.drives().single().setup)
        // Noted for what comes next, hours before it: the last drive keeps its own.
        log.note(40_000, repaired)
        assertEquals(old, log.drives().single().setup)
        log.start(hour, repaired); log.frames(hour + 100, 30); log.stop(hour + 31_000)
        assertEquals(listOf(old, repaired), log.drives().map { it.setup })
        // Noted later for the first one, by its time.
        val corrected = old.copy(airGapMm = 0.9)
        log.note(2 * hour, corrected, drive = 100)
        assertEquals(listOf(corrected, repaired), log.drives().map { it.setup })
        // Nothing was noted before the end of the drive: then it is about that one.
        val late = Log()
        late.start(0); late.frames(100, 30); late.stop(31_000); late.note(hour, old)
        assertEquals(old, late.drives().single().setup)
    }

    @Test fun logsWithoutADrive() {
        assertEquals(0, LogReader.readDrives(emptySequence()).size)
        assertEquals(0, Log().apply { note(5, old); start(6, old); stop(7) }.drives().size)
        assertEquals(2, LogReader.readDrives(sequenceOf("4B1 F0 09 33 CD 00 00 00 F9", "4B1 F4 0D 37 D1 00 00 00 0A")).single().frames.size)
    }

    /** What is shared of a drive: its own rows, what they are about, and what was noted for it later. */
    @Test fun onePartOfALog() {
        val dir = Files.createTempDirectory("p").toFile()
        val log = Log()
        log.row(0, Source.SYS, "app_start"); log.row(1, Source.SYS, "connect", "first"); log.row(2, Source.ELM, "ATZ"); log.row(3, Source.SYS, "connect", "second")
        log.start(100, old); log.frames(200, 10); log.stop(10_500)
        log.start(hour); log.frames(hour + 100, 30); log.stop(hour + 31_000)
        log.start(2 * hour); log.frames(2 * hour + 100, 30)
        val file = File(dir, "log.csv").apply { writeText(log.lines.joinToString("\n")) }
        val part = SessionLogger.part(file, hour - 1000, hour + 40_000, File(dir, "part.csv"), repaired.rows(hour + 100, hour + 100))!!
        val rows = part.readLines()
        assertEquals(SessionLogger.HEADER, rows[0])
        assertEquals(listOf("app_start", "connect"), rows.subList(1, 3).map { it.split(',')[3] })
        assertTrue(rows[2], "second" in rows[2])
        val d = LogReader.readDrives(rows.asSequence()).single()
        assertEquals(1500 to repaired, d.frames.size to d.setup)
        assertNull("nothing was logged then", SessionLogger.part(file, hour / 2, hour / 2 + 5, File(dir, "none.csv")))
        assertTrue(!File(dir, "none.csv").exists())
    }

    /** Another car: a log of its own, which begins with this connection. The old one stays as it is. */
    @Test fun anotherCarGetsItsOwnLog() {
        val log = SessionLogger(Files.createTempDirectory("v").toFile(), "GenesisBK2")
        log.log(Source.SYS, name = "connect", rawHex = "first")
        log.log(Source.CAN, id = "4B1", name = "frame", rawHex = "00")
        log.log(Source.SYS, name = "connect", rawHex = "second")
        log.log(Source.ELM, name = "0902", rawHex = "x")
        log.flush()
        val old = log.file
        log.vehicle("FA5", sameFile = false)
        log.log(Source.ELM, name = "ATZ")
        log.close()
        assertEquals(5, old.readLines().size)
        val rows = log.file.readLines()
        assertTrue(log.file.name, log.file != old && log.file.name.startsWith("OBD_FA5_"))
        assertEquals(listOf("name", "connect", "0902", "ATZ"), rows.map { it.split(',')[3] })
        assertTrue("second" in rows[1] && rows[0] == SessionLogger.HEADER)
    }

    /** Four hours at 100 km/h: the numbers stay right, and nothing piles up in the memory. */
    @Test fun fourHoursOnTheRoad() {
        fun used(): Long { repeat(3) { System.gc(); Thread.sleep(30) }; return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024 }
        val b = Bench()
        b.drive(600.0, kmh4(100.0))
        val before = used()
        b.drive(4 * 3600.0 - 600, kmh4(100.0))
        val grown = used() - before
        val r = b.report.build()
        println("LONG ${r.distanceKm} km, ${r.frames} frames, $grown KB more")
        assertEquals(400.0, r.distanceKm, 0.5)
        assertEquals(0, r.faults.size + r.stalls.sum() + r.deviations)
        assertEquals(0.0, r.missedS, 0.1)
        assertEquals(RingProfile.Shape.FLAT, r.ring(RL)!!.shape)
        assertTrue("$grown KB", grown < 4_000)
    }
}
