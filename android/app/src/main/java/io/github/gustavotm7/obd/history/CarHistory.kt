package io.github.gustavotm7.obd.history

import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.workflows.Severity
import kotlin.math.abs

/** One finished test on this car: what it said, and its numbers. */
data class Run(val timeMs: Long, val test: WorkflowId, val severity: Severity, val title: String, val values: Map<Measure, Double>)

/** Something was repaired or changed on the car. [fixed]: whether it was that, once the user knows. */
data class Repair(val timeMs: Long, val text: String, val fixed: Boolean? = null)

/** What a number was before, against now. */
class Compared(val measure: Measure, val before: Double, val now: Double, val change: Change) {
    enum class Change { SAME, BETTER, WORSE, DIFFERENT }
}

class Comparison(
    val with: With,
    /** The runs that count as "before", oldest first. */
    val runs: List<Run>,
    /** What was repaired in between. */
    val repairs: List<Repair>,
    val rows: List<Compared>,
) {
    enum class With { BEFORE_REPAIR, USUAL, LAST_TIME }
}

/**
 * The tests of one car over the time, and its repairs. What is normal differs from car to car, so each is compared with
 * itself. It says better, worse or different than before, never "faulty": that is what the tests are for.
 */
data class CarHistory(val runs: List<Run> = emptyList(), val repairs: List<Repair> = emptyList()) {
    val isEmpty: Boolean get() = runs.isEmpty() && repairs.isEmpty()

    /** A run with the time of one that is there takes its place. */
    fun with(r: Run) = copy(runs = (runs.filterNot { it.same(r) } + r).sortedBy { it.timeMs }.takeLast(MOST))
    fun without(r: Run) = copy(runs = runs.filterNot { it.same(r) })
    fun with(r: Repair) = copy(repairs = (repairs + r).sortedBy { it.timeMs }.takeLast(MOST))
    fun without(r: Repair) = copy(repairs = repairs - r)
    fun outcome(r: Repair, fixed: Boolean) = copy(repairs = repairs.map { if (it == r) it.copy(fixed = fixed) else it })

    private fun Run.same(o: Run) = timeMs == o.timeMs && test == o.test

    /** The runs of [test], oldest first. */
    fun of(test: WorkflowId): List<Run> = runs.filter { it.test == test }

    /**
     * [run] against the ones before it. The first after a repair is compared with those before that repair, each later
     * one with what is usual since then. Null if there is nothing to compare with.
     */
    fun compare(run: Run): Comparison? {
        val earlier = of(run.test).filter { it.timeMs < run.timeMs && it.values.keys.any { m -> m in run.values } }
        val last = earlier.lastOrNull() ?: return null
        val between = repairs.filter { it.timeMs in last.timeMs until run.timeMs }
        // Only runs in the same state of the car belong together: those since the repair before.
        val since = repairs.lastOrNull { it.timeMs < last.timeMs }?.timeMs ?: Long.MIN_VALUE
        val same = earlier.filter { it.timeMs > since }.takeLast(USUAL_OF)
        val with = when {
            between.isNotEmpty() -> Comparison.With.BEFORE_REPAIR
            same.size >= USUAL_FROM -> Comparison.With.USUAL
            else -> Comparison.With.LAST_TIME
        }
        val before = if (with == Comparison.With.LAST_TIME) listOf(last) else same
        val rows = run.values.entries.sortedBy { it.key }.mapNotNull { (m, now) ->
            val was = before.mapNotNull { it.values[m] }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Compared(m, median(was), now, change(m, was, now))
        }
        return Comparison(with, before, between, rows)
    }

    fun encode(): String = (
        runs.map { r -> listOf("run", r.timeMs, r.test.name, r.severity.name, clean(r.title), r.values.entries.joinToString(";") { "${it.key.name}=${it.value}" }) } +
            repairs.map { listOf("repair", it.timeMs, clean(it.text), when (it.fixed) { true -> "fixed"; false -> "not"; null -> "" }) }
        ).joinToString("\n") { it.joinToString("\t") }

    companion object {
        /** A test a week for years. */
        private const val MOST = 1000
        private const val USUAL_FROM = 3
        private const val USUAL_OF = 6

        private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

        fun decode(text: String?): CarHistory {
            val runs = ArrayList<Run>()
            val repairs = ArrayList<Repair>()
            for (l in text.orEmpty().lines()) {
                val f = l.split('\t')
                val t = f.getOrNull(1)?.toLongOrNull() ?: continue
                if (f[0] == "repair" && f.size > 2) repairs += Repair(t, f[2], when (f.getOrNull(3)) { "fixed" -> true; "not" -> false; else -> null })
                if (f[0] != "run" || f.size < 6) continue
                // A test or a number that a later version no longer has is left out.
                val test = WorkflowId.entries.firstOrNull { it.name == f[2] } ?: continue
                val severity = Severity.entries.firstOrNull { it.name == f[3] } ?: continue
                val values = f[5].split(';').mapNotNull { v -> Measure.of(v.substringBefore('='))?.let { m -> v.substringAfter('=').toDoubleOrNull()?.let { m to it } } }.toMap()
                runs += Run(t, test, severity, f[4], values)
            }
            return CarHistory(runs, repairs)
        }

        fun median(v: List<Double>): Double = v.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

        private fun change(m: Measure, was: List<Double>, now: Double): Compared.Change {
            val before = median(was)
            // Some cars' readings jump by themselves: what it has shown before, in enough tests, is nothing new.
            if (abs(now - before) <= m.noise || was.size >= 4 && now in was.min()..was.max()) return Compared.Change.SAME
            val better = when (m.good) {
                Good.HIGH -> now > before
                Good.LOW -> now < before
                // From too rich to as much too lean is no progress.
                Good.NEAR -> (abs(before - m.target) - abs(now - m.target)).let { d -> if (abs(d) <= m.noise / 2) null else d > 0 }
                Good.NEITHER -> null
            }
            return when (better) { true -> Compared.Change.BETTER; false -> Compared.Change.WORSE; null -> Compared.Change.DIFFERENT }
        }
    }
}
