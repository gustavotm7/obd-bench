package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.util.Units
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest {
    @Test fun goesThroughTheLog() {
        val log = SessionLogger(Files.createTempDirectory("s").toFile(), "GenesisBK2")
        val first = Setup("new, 25A5040", 1.6, null, "suspected \"cracked\" ring", "line one\nline two")
        log.add(first.rows(1))
        log.log("SYS", name = "wheel_monitor_start")
        log.flush()
        assertEquals(first.copy(note = "line one\\nline two"), Setup.read(log.file.readText()))
        // Changed later: the last one counts, also where an entry was taken out.
        val second = Setup("new", 0.0, 1.05)
        log.add(second.rows(2))
        log.flush()
        assertEquals(second, Setup.read(log.file.readText()))
        assertTrue(Setup.read("timestamp_ms,source,id,name,raw_hex,value,unit").isEmpty)
    }

    @Test fun inWords() {
        assertEquals("sensor: new · spacer 1.6 mm · air gap not measured", Setup("new", 1.6).text())
        assertEquals("no spacer · air gap 1.05 mm · ring: new axle · test", Setup("", 0.0, 1.05, "new axle", "test").text())
        assertEquals(listOf("Spacer" to "none", "Air gap" to "1.05 mm"), Setup("", 0.0, 1.05).entries())
        try {
            Units.current = Units.US
            assertTrue(Setup("new", 1.6, 1.05).text(), "mm" !in Setup("new", 1.6, 1.05).text())
        } finally {
            Units.current = Units.METRIC
        }
    }

    /** The phone slept for 205 s at 100 km/h. The frames it had kept come first, then a hole, then those of now. */
    @Test fun afterASleepNothingIsMadeUp() {
        for (standing in listOf(false, true)) {
            val v = if (standing) 0.0 else 100.0
            val b = Bench()
            b.drive(20.0, kmh4(v))
            fun feed(t: Long, n: IntArray, window: Boolean = false) {
                if (window) b.calc.windowStarts()
                val s = b.calc.onFrame(t, n)
                b.report.onStep(s, b.det.onStep(s, t, ""), b.det)
            }
            b.calc.windowStarts()
            b.drive(1.0, kmh4(v))
            val awake = b.sim.t + 205_000
            repeat(500) { feed(awake + it / 20, b.sim.frame(kmh4(v)).second) } // 10 s of old frames within a moment
            while (b.sim.t < awake + 25) b.sim.frame(kmh4(v))
            repeat(20) { val (t, n) = b.sim.frame(kmh4(v)); feed(t, n) }
            b.sim.frame(kmh4(v), 100).let { (t, n) -> feed(t, n, window = true) }
            repeat(500) { val (t, n) = b.sim.frame(kmh4(v)); feed(t, n) }
            val r = b.report.build()
            println("$v km/h: ${r.distanceKm} km, missed ${r.missedS} s of ${r.durationS} s, max ${r.maxKmh}")
            assertEquals("the sleep, without what was kept of it", 195.0, r.missedS, 2.0)
            assertEquals("41 s were recorded", v * 41.4 / 3600, r.distanceKm, 0.03)
            assertEquals(v, r.maxKmh, 2.0)
            assertEquals(0, r.faults.size + r.stalls.sum() + r.deviations)
        }
    }
}
