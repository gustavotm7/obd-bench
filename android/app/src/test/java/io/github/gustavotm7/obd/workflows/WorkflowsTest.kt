package io.github.gustavotm7.obd.workflows

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {
    private fun top(f: List<Finding>) = f.first()

    @Test fun battery() {
        val good = BatteryAnalysis.evaluate(12.7, 10.4, 14.2, 13.9)
        assertTrue(good.none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertEquals(Severity.BAD, top(BatteryAnalysis.evaluate(11.8, 10.4, 14.2, 13.9)).severity)
        assertTrue(BatteryAnalysis.evaluate(12.6, 9.3, 14.2, null).any { it.title.contains("weak") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 12.6, null).any { it.title.contains("not charging") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 15.4, null).any { it.title.contains("too high") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 14.3, 13.6).any { it.title.contains("pull charging down") })
    }

    @Test fun trims() {
        fun t(total: Double) = Trims(total / 2, total / 2, 50)
        assertEquals("Fuel trims normal", top(TrimAnalysis.evaluate(t(4.0), t(2.0))).title)
        assertTrue(top(TrimAnalysis.evaluate(t(18.0), t(4.0))).title.contains("unmetered air"))
        assertTrue(top(TrimAnalysis.evaluate(t(16.0), t(15.0))).title.contains("fuel delivery or MAF"))
        assertEquals("Lean at 2,500 rpm, not at idle", top(TrimAnalysis.evaluate(t(3.0), t(14.0))).title)
        assertTrue(top(TrimAnalysis.evaluate(t(-15.0), t(-12.0))).title.contains("Rich"))
    }

    /** The real car on 2 January 2027: no MAF, no catalyst, and nothing may send its owner to clean a sensor it does not have. */
    @Test fun trimsWithoutMaf() {
        val idle = Trims(-1.4, 3.1, 200, 1.0)
        val f = top(TrimAnalysis.evaluate(idle, Trims(-0.1, 13.3, 200, 1.0), maf = false, noCatalyst = true))
        assertEquals("Lean at 2,500 rpm, not at idle", f.title)
        assertEquals(listOf("More air than calibrated for: no catalyst", "Fuel pressure too low", "MAP or intake air temperature sensor"), f.causes.map { it.name })
        assertEquals("fuel pressure first where nothing else is known", "Fuel pressure too low", top(TrimAnalysis.evaluate(idle, Trims(-0.1, 13.3, 200), maf = false)).causes.first().name)
        for (i in listOf(-15.0, 2.0, 15.0)) for (c in listOf(-15.0, 2.0, 15.0)) assertTrue("MAF" !in top(TrimAnalysis.evaluate(Trims(0.0, i, 50), Trims(0.0, c, 50), maf = false)).text())
        // The ECU does not correct: what stands there was learned at some other time.
        val open = top(TrimAnalysis.evaluate(idle, Trims(0.0, 13.3, 200, 0.0), maf = false))
        assertEquals(Severity.WARN to "Open loop at 2,500 rpm: the trims there are old values", open.severity to open.title)
    }

    @Test fun misfire() {
        // 46, then records: MID, TID, unit, value(2), min(2), max(2)
        val msg = listOf(0x46, 0xA2, 0x0B, 0x24, 0, 20, 0, 0, 0, 0xFF, 0xA2, 0x0C, 0x24, 0, 45, 0, 0, 0, 0xFF)
        assertEquals(listOf(MisfireCount(1, 45, 20)), MisfireAnalysis.parse(msg))
        val counts = listOf(MisfireCount(1, 45, 20), MisfireCount(2, 0, 0), MisfireCount(3, 2, 1), MisfireCount(4, 0, 0))
        assertEquals(1, MisfireAnalysis.worst(counts)!!.cylinder)
        // Cylinder 5 of a four-cylinder engine: zero, and no average. It goes, unless it counted something.
        val unused = MisfireCount(5, 0, null)
        for (known in listOf(null, 4)) assertEquals(counts, MisfireAnalysis.fitted(counts + unused, known))
        assertEquals(5, MisfireAnalysis.fitted(counts + MisfireCount(5, 3, null), null).size)
        assertEquals("a car that gives no averages at all", 5, MisfireAnalysis.fitted((1..5).map { MisfireCount(it, 0, null) }, null).size)
        assertEquals(null, MisfireAnalysis.worst(listOf(MisfireCount(1, 10, 0), MisfireCount(2, 8, 0))))
        assertTrue(MisfireAnalysis.decided(1, 2, listOf(MisfireCount(1, 0, 0), MisfireCount(2, 9, 0))))
        assertTrue(!MisfireAnalysis.decided(1, 2, listOf(MisfireCount(1, 5, 0), MisfireCount(2, 4, 0))))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 1, 0), MisfireCount(2, 40, 0)))).title.contains("replace the coil"))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 40, 0), MisfireCount(2, 0, 0)))).title.contains("not the coil"))
    }
}
