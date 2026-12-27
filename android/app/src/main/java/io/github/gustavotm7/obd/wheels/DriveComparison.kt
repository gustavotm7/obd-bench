package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.util.Locale

/**
 * Two recorded drives side by side: did the repair help? The older one is "before". The tone ring comes first:
 * it shows in any normal drive, without waiting for a fault.
 */
class DriveComparison(a: DriveReport, b: DriveReport, setupA: Setup = Setup(), setupB: Setup = Setup()) {
    private val inOrder = a.startWallMs <= b.startWallMs
    val before = if (inOrder) a else b
    val after = if (inOrder) b else a
    private val was = if (inOrder) setupA else setupB
    private val now = if (inOrder) setupB else setupA

    class Row(val what: String, val before: String, val after: String)

    enum class Outcome { STILL_THERE, NOT_PROVEN, RING_GOOD, FIXED }

    private fun DriveReport.rl() = faults.filter { it.wheel == RL }

    val rows: List<Row> = run {
        fun row(what: String, of: (DriveReport) -> String) = Row(what, of(before), of(after))
        fun ratio(v: Double?) = v?.let { "%.4f".format(Locale.US, it) } ?: "—"
        // First what was different, as far as it is noted.
        val setups = listOf(was, now).map { it.entries().toMap() }
        setups.flatMap { it.keys }.distinct().map { k -> Row(k, setups[0][k] ?: "—", setups[1][k] ?: "—") } + listOf(
            row("Tone ring RL") { it.ringState(RL) },
            row("Extra gap, approx.") { r -> r.ring(RL)?.extraGapMm?.let { shown(it, "mm", 1) } ?: "—" },
            row("Tone ring RR") { it.ringState(RR) },
            row("RL faults") { r -> r.rl().size.toString() + if (r.rl().isEmpty()) "" else r.rl().joinToString(prefix = " at ", postfix = " " + unitShown("km/h")) { f -> f.speedKmh?.let { numberShown(it, "km/h") } ?: "?" } },
            row("At the start") { r -> if (RL in r.latchedAtStart) "already latched" else "fine" },
            row("Turns to the fault") { r -> r.rl().mapNotNull { it.since }.joinToString { "%.0f".format(Locale.US, it.turns) }.ifEmpty { "—" } },
            row("Above ${shown(95.0, "km/h")}") { (if (it.fastS < 60) "%.0f s, ".format(Locale.US, it.fastS) else "") + shown(it.fastKm, "km", 1) },
            row("RL/RR on straights") { ratio(it.rlRrStraight) },
            row("Distance") { shown(it.distanceKm, "km", 1) },
        )
    }

    private val ring = after.ring(RL)
    private val steps = " (before: ${before.ringState(RL)}, after: ${after.ringState(RL)})"

    /** What is missing before C1207 counts as fixed. */
    private val open = listOfNotNull(
        after.tooShort()?.let { "$it (needs ${shown(DriveReport.NEEDED_KM, "km", 0)})." },
        if (after.rlRrStraight == null) "Not enough straight road to compare left and right." else if (after.rlRrStraight !in 0.99..1.01) "Left and right differ by more than 1 % on straights." else null,
    )

    val outcome: Outcome = when {
        after.rl().isNotEmpty() || ring?.bad == true -> Outcome.STILL_THERE
        ring?.shape != RingProfile.Shape.FLAT -> Outcome.NOT_PROVEN
        open.isNotEmpty() -> Outcome.RING_GOOD
        else -> Outcome.FIXED
    }

    val verdict: String = run {
        val bad = after.ringResult()
        val faults = after.rl().size
        when (outcome) {
            Outcome.STILL_THERE -> if (faults == 0) "No fault in the later drive, but $bad$steps. Not fixed." else
                "$faults RL fault(s) in the later drive, ${before.rl().size} in the earlier one. " + (bad?.let { it.replaceFirstChar(Char::uppercase) + "$steps. Not fixed." } ?: "Not fixed.")
            Outcome.NOT_PROVEN -> "The later drive is too short to judge the RL ring: that takes about ${shown(0.6, "km", 1)} above ${shown(30.0, "km/h")}."
            Outcome.RING_GOOD -> "The RL ring is healthy$steps. The fault is another question: " + open.joinToString(" ") + " Read the ABS codes after it."
            Outcome.FIXED -> "The RL ring is healthy$steps, there was no RL fault, and the drive was long and fast enough. If the ABS has no C1207 either, it is fixed."
        }
    }

    fun toText(): String = "Before and after\n$verdict\n\n" + rows.joinToString("\n") { "${it.what}: ${it.before} → ${it.after}" }
}
