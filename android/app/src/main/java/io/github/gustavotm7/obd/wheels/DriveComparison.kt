package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.util.Locale

/** Two recorded drives side by side: did the repair help? The older one is "before". */
class DriveComparison(a: DriveReport, b: DriveReport) {
    val before = if (a.startWallMs <= b.startWallMs) a else b
    val after = if (a.startWallMs <= b.startWallMs) b else a

    class Row(val what: String, val before: String, val after: String)

    enum class Outcome { STILL_THERE, NOT_PROVEN, FIXED }

    private fun DriveReport.rl() = faults.filter { it.wheel == RL }

    val rows: List<Row> = run {
        fun row(what: String, of: (DriveReport) -> String) = Row(what, of(before), of(after))
        fun ratio(v: Double?) = v?.let { "%.4f".format(Locale.US, it) } ?: "—"
        listOf(
            row("RL faults") { r -> r.rl().size.toString() + if (r.rl().isEmpty()) "" else r.rl().joinToString(prefix = " at ", postfix = " " + unitShown("km/h")) { f -> f.speedKmh?.let { numberShown(it, "km/h") } ?: "?" } },
            row("At the start") { r -> if (RL in r.latchedAtStart) "already latched" else "fine" },
            row("Turns to the fault") { r -> r.rl().mapNotNull { it.since }.joinToString { "%.0f".format(Locale.US, it.turns) }.ifEmpty { "—" } },
            row("Above ${shown(95.0, "km/h")}") { shown(it.fastKm, "km", 1) },
            row("RL/RR on straights") { ratio(it.rlRrStraight) },
            row("Once per turn, RL") { r -> r.oncePerTurn?.takeIf { it.enough }?.let { "%.2f pulses".format(Locale.US, it.rl) } ?: "—" },
            row("Once per turn, RR") { r -> r.oncePerTurn?.takeIf { it.enough }?.let { "%.2f pulses".format(Locale.US, it.rr) } ?: "—" },
            row("Distance") { shown(it.distanceKm, "km", 1) },
        )
    }

    /** What the later drive still leaves open. */
    private val open = listOfNotNull(
        if (after.fastKm < 20) "it has only ${shown(after.fastKm, "km", 1)} above ${shown(95.0, "km/h")} (needs ${shown(20.0, "km", 0)})" else null,
        if (after.rlRrStraight == null) "it has not enough straight road to compare left and right" else if (after.rlRrStraight !in 0.99..1.01) "left / right is not within 1 % on straights" else null,
        if (after.oncePerTurn?.clear == true) "the signal still repeats with every turn of the wheel (%.2f pulses)".format(Locale.US, after.oncePerTurn.rl) else null,
    )

    val outcome: Outcome = when {
        after.rl().isNotEmpty() -> Outcome.STILL_THERE
        open.isNotEmpty() -> Outcome.NOT_PROVEN
        else -> Outcome.FIXED
    }

    val verdict: String = when (outcome) {
        Outcome.STILL_THERE -> "Still there: ${after.rl().size} RL fault(s) in the later drive, ${before.rl().size} in the earlier one."
        Outcome.NOT_PROVEN -> "No RL fault in the later drive, but it does not prove the repair: " + open.joinToString("; ") + "."
        Outcome.FIXED -> "No RL fault in the later drive, left and right agree, and it was long enough. Read the ABS codes as well: without C1207 it is fixed." +
            if (before.oncePerTurn?.clear == true) " The rhythm of once per turn is gone too." else ""
    }

    fun toText(): String = "Before and after\n$verdict\n\n" + rows.joinToString("\n") { "${it.what}: ${it.before} → ${it.after}" }
}
