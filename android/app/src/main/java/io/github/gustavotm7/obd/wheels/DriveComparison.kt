package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.util.Locale

/**
 * Two recorded drives side by side: did the repair help? The older one is "before". The tone ring comes first:
 * it shows in any normal drive, without waiting for a fault.
 */
class DriveComparison(a: DriveReport, b: DriveReport) {
    val before = if (a.startWallMs <= b.startWallMs) a else b
    val after = if (a.startWallMs <= b.startWallMs) b else a

    class Row(val what: String, val before: String, val after: String)

    enum class Outcome { STILL_THERE, NOT_PROVEN, RING_GOOD, FIXED }

    private fun DriveReport.rl() = faults.filter { it.wheel == RL }

    val rows: List<Row> = run {
        fun row(what: String, of: (DriveReport) -> String) = Row(what, of(before), of(after))
        fun ratio(v: Double?) = v?.let { "%.4f".format(Locale.US, it) } ?: "—"
        listOf(
            row("Tone ring RL") { it.ringState(RL) },
            row("Tone ring RR") { it.ringState(RR) },
            row("RL faults") { r -> r.rl().size.toString() + if (r.rl().isEmpty()) "" else r.rl().joinToString(prefix = " at ", postfix = " " + unitShown("km/h")) { f -> f.speedKmh?.let { numberShown(it, "km/h") } ?: "?" } },
            row("At the start") { r -> if (RL in r.latchedAtStart) "already latched" else "fine" },
            row("Turns to the fault") { r -> r.rl().mapNotNull { it.since }.joinToString { "%.0f".format(Locale.US, it.turns) }.ifEmpty { "—" } },
            row("Above ${shown(95.0, "km/h")}") { shown(it.fastKm, "km", 1) },
            row("RL/RR on straights") { ratio(it.rlRrStraight) },
            row("Distance") { shown(it.distanceKm, "km", 1) },
        )
    }

    private val ring = after.ring(RL)
    private val ringText = (if (before.ring(RL)?.bad == true) "before: ${before.ringState(RL)}, " else "") + "after: ${after.ringState(RL)}"

    /** What is missing before C1207 counts as fixed. */
    private val open = listOfNotNull(
        if (after.fastKm < 20) "20 km above ${shown(95.0, "km/h")} (so far ${shown(after.fastKm, "km", 1)})" else null,
        if (after.rlRrStraight == null) "enough straight road to compare left and right" else if (after.rlRrStraight !in 0.99..1.01) "left like right on straights, within 1 %" else null,
        "no C1207 in the ABS after it",
    )

    val outcome: Outcome = when {
        after.rl().isNotEmpty() || ring?.bad == true -> Outcome.STILL_THERE
        ring?.shape != RingProfile.Shape.FLAT -> Outcome.NOT_PROVEN
        open.size > 1 -> Outcome.RING_GOOD
        else -> Outcome.FIXED
    }

    val verdict: String = when (outcome) {
        Outcome.STILL_THERE -> listOfNotNull(
            if (ring?.bad == true) "The rear left tone ring is still bad ($ringText)." else null,
            if (after.rl().isNotEmpty()) "${after.rl().size} RL fault(s) in the later drive, ${before.rl().size} in the earlier one." else null,
        ).joinToString(" ")
        Outcome.NOT_PROVEN -> "The later drive is too short to judge the rear left tone ring: it takes about ${shown(0.6, "km", 1)} above ${shown(30.0, "km/h")}."
        Outcome.RING_GOOD -> "The rear left tone ring is healthy ($ringText). Before C1207 counts as fixed it needs: ${open.joinToString(", ")}."
        Outcome.FIXED -> "The rear left tone ring is healthy ($ringText), no RL fault, and the drive was long and fast enough. Without C1207 in the ABS it is fixed."
    }

    fun toText(): String = "Before and after\n$verdict\n\n" + rows.joinToString("\n") { "${it.what}: ${it.before} → ${it.after}" }
}
