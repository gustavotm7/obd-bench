package io.github.gustavotm7.obd.history

import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.history.Compared.Change
import io.github.gustavotm7.obd.history.Comparison.With
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.workflows.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarHistoryTest {
    private fun run(t: Long, vararg v: Pair<Measure, Double>, test: WorkflowId = WorkflowId.FUEL_TRIMS) = Run(t, test, Severity.OK, "Run $t", mapOf(*v))
    private fun trims(t: Long, idle: Double) = run(t, Measure.TRIM_IDLE to idle)
    private fun history(vararg r: Run, repairs: List<Repair> = emptyList()) = CarHistory(r.toList(), repairs)

    @Test fun isKeptAsText() {
        val h = history(
            Run(5, WorkflowId.BATTERY, Severity.WARN, "Resting 12.10 V\tlow\n(two lines)", mapOf(Measure.BATTERY_REST to 12.1, Measure.BATTERY_CRANK to 9.6)),
            Run(6, WorkflowId.MISFIRE, Severity.BAD, "#3 misfires", emptyMap()), repairs = listOf(Repair(7, "new axle; sensor=new, 100 %"), Repair(8, "hose", true), Repair(9, "plugs", false)),
        )
        val back = CarHistory.decode(h.encode())
        assertEquals(h.copy(runs = listOf(h.runs[0].copy(title = "Resting 12.10 V low (two lines)"), h.runs[1])), back)
        // What a later version does not know any more is left out, and the rest stays.
        val odd = h.encode().replace("BATTERY_CRANK", "SOMETHING_ELSE") + "\nrun\t9\tNO_SUCH_TEST\tOK\tx\t\nrubbish\n\trun\n"
        assertEquals(setOf(Measure.BATTERY_REST), CarHistory.decode(odd).runs[0].values.keys)
        assertEquals(2, CarHistory.decode(odd).runs.size)
        assertEquals("from before the question was asked", Repair(7, "x"), CarHistory.decode("repair\t7\tx").repairs.single())
        assertTrue(CarHistory.decode(null).isEmpty && CarHistory.decode("").isEmpty)
    }

    @Test fun firstThenLastTimeThenUsual() {
        val a = trims(1, 2.0); val b = trims(2, 4.0); val c = trims(3, 3.0); val d = trims(4, 12.0)
        val h = history(a, b, c, d)
        assertNull("nothing before it", h.compare(a))
        assertEquals(With.LAST_TIME, h.compare(b)!!.with)
        assertEquals("only the last one", 4.0, h.compare(c)!!.rows.single().before, 0.0)
        val now = h.compare(d)!!
        assertEquals(With.USUAL to 3, now.with to now.runs.size)
        assertEquals(Triple(3.0, 12.0, Change.WORSE), now.rows.single().let { Triple(it.before, it.now, it.change) })
        // Another test, and numbers that the other one does not have, are not compared.
        assertNull(h.with(run(9, Measure.BATTERY_REST to 12.5, test = WorkflowId.BATTERY)).let { it.compare(it.of(WorkflowId.BATTERY).single()) })
        assertNull(history(a, run(5, Measure.TRIM_2500 to 1.0)).let { it.compare(it.runs[1]) })
    }

    /** The first test after a repair is held against those before it; the next ones against the new state. */
    @Test fun beforeAndAfterARepair() {
        val sick = listOf(trims(10, 14.0), trims(20, 16.0))
        val fixed = Repair(25, "intake hose")
        val h = CarHistory(sick + trims(30, 2.0), listOf(fixed))
        val c = h.compare(h.runs.last())!!
        assertEquals(With.BEFORE_REPAIR, c.with)
        assertEquals(listOf(fixed), c.repairs)
        assertEquals(15.0 to Change.BETTER, c.rows.single().let { it.before to it.change })
        val later = h.with(trims(40, 3.0)).with(trims(50, 9.0))
        assertEquals("the sick time does not count any more", 2.0 to With.LAST_TIME, later.compare(later.runs[3])!!.let { it.rows.single().before to it.with })
        assertEquals(3.0 to Change.WORSE, later.compare(later.runs[4])!!.rows.single().let { it.before to it.change })
        // Noted on the result page, after the test: just before it.
        val noted = CarHistory(sick + trims(30, 2.0)).with(Repair(29, "hose"))
        assertEquals(With.BEFORE_REPAIR, noted.compare(noted.runs.last())!!.with)
        // A repair before the first test ever has nothing to be compared with.
        assertNull(CarHistory(listOf(trims(30, 2.0)), listOf(fixed)).let { it.compare(it.runs[0]) })
    }

    @Test fun smallChangesAreNone() {
        fun change(m: Measure, before: Double, now: Double) = history(run(1, m to before), run(2, m to now)).let { it.compare(it.runs[1])!!.rows.single().change }
        assertEquals(Change.SAME, change(Measure.TRIM_IDLE, 1.0, 3.9))
        assertEquals(Change.SAME, change(Measure.BATTERY_REST, 12.6, 12.5))
        assertEquals(Change.WORSE, change(Measure.BATTERY_REST, 12.6, 12.3))
        assertEquals(Change.BETTER, change(Measure.RING_RL, 0.9, 0.06))
        assertEquals(Change.SAME, change(Measure.RING_RL, 0.94, 0.78))
        // As far off on the other side is different, not better.
        assertEquals(Change.DIFFERENT, change(Measure.TRIM_IDLE, 10.0, -9.5))
        assertEquals(Change.BETTER, change(Measure.TRIM_IDLE, -12.0, 1.0))
        assertEquals("the weather does that too", Change.DIFFERENT, change(Measure.WARM_MINUTES, 6.0, 12.0))
        assertEquals(Change.WORSE, change(Measure.LEFT_RIGHT, 1.0001, 0.985))
    }

    /** A car whose readings jump by themselves is not called worse for it. A slow drift still shows. */
    @Test fun theCarsOwnSpreadCounts() {
        val restless = listOf(-5.0, 5.0, -4.0, 6.0, -6.0).mapIndexed { i, v -> trims(i + 1L, v) }
        val calm = listOf(0.0, 0.2, -0.1, 0.1, 0.0).mapIndexed { i, v -> trims(i + 1L, v) }
        fun last(before: List<Run>) = CarHistory(before + trims(99, 5.5)).let { it.compare(it.runs.last())!!.rows.single().change }
        assertEquals(Change.SAME, last(restless))
        assertEquals(Change.WORSE, last(calm))
        val drift = CarHistory(listOf(1.0, 2.0, 3.0, 4.0, 5.0).mapIndexed { i, v -> trims(i + 1L, v) } + trims(99, 6.5))
        assertEquals(Change.WORSE, drift.compare(drift.runs.last())!!.rows.single().change)
    }

    @Test fun removing() {
        val h = history(trims(1, 1.0), trims(2, 2.0), repairs = listOf(Repair(3, "x")))
        assertEquals(1, h.without(h.runs[0]).runs.size)
        assertEquals(0, h.without(h.repairs[0]).repairs.size)
        assertEquals("the same run again takes its place", listOf(1.0, 5.0), h.with(trims(2, 5.0)).runs.map { it.values.getValue(Measure.TRIM_IDLE) })
    }

    @Test fun inWords() {
        assertEquals("+12.3 %", Measure.TRIM_IDLE.text(12.34))
        assertEquals("-3.0 %", Measure.TRIM_IDLE.text(-3.0))
        assertEquals("12.61 V", Measure.BATTERY_REST.text(12.61))
        assertEquals("0.9987", Measure.LEFT_RIGHT.text(0.9987))
        assertEquals("0.06 pulses", Measure.RING_RL.text(0.061))
        try {
            Units.current = Units.US
            assertEquals("16.0 psi", Measure.BOOST.text(1.1).replace("15.95", "16.0"))
            assertTrue(Measure.WARM_MINUTES.title, "176" in Measure.WARM_MINUTES.title)
        } finally {
            Units.current = Units.METRIC
        }
    }
}
