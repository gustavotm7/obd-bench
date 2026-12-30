package io.github.gustavotm7.obd.log

import io.github.gustavotm7.obd.log.LogBook.Kind
import io.github.gustavotm7.obd.wheels.Recorded
import io.github.gustavotm7.obd.workflows.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the real log of 28 December says about its drive; the recorded frames are kept without it. */
val DEC_28_REPORT = """
1798498187595,REPORT,4B1,Start,,2026-12-28 17:47:24,
1798498187595,REPORT,4B1,Distance,,1.96 km (max 76 km/h),
1798498187595,REPORT,4B1,Fault 1,,"RL at 17:49:45, 52 km/h, ratio before 0.997, after 2 min, 1.90 km",
1798498187597,REPORT,4B1,Verdict,,RL 1 fault(s) at 52 km/h. RL/RR on straights 1.000. The RL ring has an uneven gap,
1798498188895,REPORT,,workflow Wheel speed sensor (C1207),BAD,"RL fault reproduced at 52 km/h — It came after 2 min, 1.90 km.",
1798498188895,REPORT,,workflow Wheel speed sensor (C1207),BAD,"The RL ring has an uneven gap — RL: one sharp step of 0.9 pulses in every turn of the wheel.",
1798498188895,REPORT,,workflow Wheel speed sensor (C1207),INFO,2 min recorded,
""".trimStart()

class LogBookTest {
    private fun of(name: String) = LogBook.read(Recorded.text(name).lineSequence())!!
    private fun rows(vararg r: List<String>) = LogBook.read((listOf(SessionLogger.HEADER) + r.mapIndexed { i, f -> SessionLogger.formatRow(1_000_000L + i * 1000, f[0], f[1], f[2], f[3], f[4], "") }).asSequence())!!

    /** The real wheel test of 28 December. */
    @Test fun theDriveOf28December() {
        val s = LogBook.read((Recorded.text("genesis_20261228_174721.csv.gz").trimEnd() + "\n" + DEC_28_REPORT).lineSequence())!!
        val drive = s.events.single { it.kind == Kind.DRIVE }
        assertEquals("Drive, 1.96 km: RL 1 fault(s) at 52 km/h", drive.title)
        assertEquals(Severity.BAD, drive.severity)
        assertTrue(drive.details.any { it.startsWith("Fault 1: RL at 17:49:45") })
        val test = s.events.single { it.kind == Kind.TEST }
        assertEquals("Wheel speed sensor (C1207): RL fault reproduced at 52 km/h", test.title)
        assertTrue(s.frames > 6000)
        assertEquals(listOf(test.title, "Codes: ECU 7D1 C1207"), s.headline().map { it.title })
    }

    /** The rest of that evening: read, clearing refused, and another code. */
    @Test fun codesAndClearing() {
        val s = rows(
            listOf("SYS", "", "app_start", "v0.1.76 Android 17", "GenesisBK2"),
            listOf("SYS", "", "connect", "SPP VEEPEAK (BT_ADDRESS_REMOVED)", ""),
            listOf("SYS", "", "ready", "ELM327 v1.5", "13.6V"),
            listOf("DIAG", "7E8", "codes", "", "stored [P0420] pending [P0420] permanent [P0420]"),
            listOf("DIAG", "7B3", "module_read", "7BB 03 19 02 FF", "FAILED No valid reply"),
            listOf("DIAG", "7D1", "module_read", "7D9 05 58 01 52 07 F8", "1 code(s) C1207/F8"),
            listOf("DIAG", "7E0", "module_read", "7E8 05 58 01 04 20 B1", "1 code(s) P0420/B1"),
            listOf("SYS", "", "module_scan_done", "7D1:ABS / ESC 7E0:Engine (ECM)", "2"),
            listOf("DIAG", "7E8", "freeze_frames", "", "#0 P0420: Engine speed 2622 rpm"),
            listOf("REPORT", "7D1", "codes before clearing", "C1207", "ABS / ESC: C1207 (Status F8)"),
            listOf("DIAG", "7D1", "module_clear", "7D9 03 54 FF 00", "Codes cleared"),
            listOf("DIAG", "7D1", "module_read", "7D9 02 58 00", "No codes stored"),
            listOf("REPORT", "ENGINE", "codes before clearing", "P0420", "Engine: P0420 (Stored)"),
            listOf("DIAG", "7E8", "clear_codes", "", "all not confirmed: the engine is running"),
            listOf("DIAG", "7E8", "codes", "", "stored [P0420] pending [P0420, P050B] permanent [P0420]"),
            listOf("SYS", "", "link_lost", "SPP VEEPEAK", ""),
        )
        assertEquals(
            listOf(
                "Connected: SPP VEEPEAK", "Codes: Engine P0420 · ABS / ESC C1207", "ABS / ESC cleared", "No codes: ABS / ESC",
                "Engine not cleared", "Codes: Engine P0420, P050B", "Connection lost",
            ),
            s.events.map { it.title },
        )
        val first = s.events[1]
        assertEquals(listOf("Engine: P0420 (stored, pending, permanent)", "ABS / ESC: C1207", "Could not be read: ECU 7B3", "Freeze frame P0420: Engine speed 2622 rpm"), first.details)
        assertEquals(listOf("the engine is running", "Before: P0420 (Stored)"), s.events[4].details)
        // What is there at the end, over all ECUs.
        assertEquals("Codes: Engine P0420, P050B", s.headline().single().title)
        assertEquals(listOf("Engine: P0420 (stored, pending, permanent), P050B (pending)", "No codes: ABS / ESC", "Could not be read: ECU 7B3"), s.codes!!.details)
    }

    /** The same codes read again say nothing new, however often. */
    @Test fun onlyWhatChanged() {
        val read = listOf("DIAG", "7E8", "codes", "", "stored [] pending [] permanent []")
        val scan = listOf("SYS", "", "module_scan_done", "", "0")
        val s = rows(read, scan, read, scan, read)
        assertEquals(listOf("No codes: Engine"), s.events.map { it.title })
        assertEquals(Severity.OK, s.events.single().severity)
    }

    @Test fun nothingInIt() {
        assertNull(LogBook.read(sequenceOf(SessionLogger.HEADER)))
        val s = rows(listOf("SYS", "", "app_start", "v0.1.76", ""), listOf("SYS", "", "connect_cancelled", "SPP", ""), listOf("SYS", "", "connect_failed", "read failed", ""))
        assertTrue(s.empty && s.events.isEmpty())
        assertFalse(rows(listOf("SYS", "", "ready", "ELM327 v1.5", "12.4V")).empty)
    }

    /** Older versions wrote their logs a little differently. */
    @Test fun olderLogs() {
        val s = of("genesis_20261222_232630.csv.gz")
        assertEquals(6, s.events.count { it.title == "ABS / ESC cleared" })
        assertTrue(s.events.any { it.title == "Codes: ABS / ESC C1207" })
    }

    /** "Not read" is never "no codes", and the gearbox has its own. */
    @Test fun notReadAndOthers() {
        fun codes(v: String) = rows(listOf("DIAG", "7E8", "codes", "", v)).events.single()
        val none = codes("NOT READ (no answer) stored [] pending [] permanent []")
        assertEquals("Codes could not be read" to Severity.WARN, none.title to none.severity)
        assertEquals("Codes: Engine P0301 · ECU 7E1 P0715", codes("stored [P0301] pending [] permanent [] · 7E9: [P0715]").title)
        assertEquals(listOf("Could not be read: ECU 7E1"), codes("stored [] pending [] permanent [] · 7E9: NOT READ (no answer) []").details)
    }
}
