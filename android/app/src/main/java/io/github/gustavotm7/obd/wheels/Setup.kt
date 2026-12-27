package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.unitShown

/**
 * What was fitted at the wheel on a drive, noted by the user: two logs say little about a repair when nobody
 * knows any more what was different. It is in the log as rows of its own, for each drive.
 */
data class Setup(
    val sensor: String = "",
    /** Under the sensor; 0 is none. */
    val spacerMm: Double? = null,
    /** From sensor to ring, as the user measured it. */
    val airGapMm: Double? = null,
    val ring: String = "",
    val note: String = "",
) {
    val isEmpty: Boolean get() = this == Setup()

    /** Label and value of everything that is noted. */
    fun entries(): List<Pair<String, String>> = listOf(
        "Sensor" to sensor, "Spacer" to spacerText(), "Air gap" to (airGapMm?.let(::mm) ?: ""), "Axle / ring" to ring, "Note" to note,
    ).filter { it.second.isNotBlank() }

    private fun spacerText() = when (spacerMm) { null -> ""; 0.0 -> "none"; else -> mm(spacerMm) }

    /** In one line. */
    fun text(): String = listOf(
        if (sensor.isBlank()) "" else "sensor: $sensor", when (spacerMm) { null -> ""; 0.0 -> "no spacer"; else -> "spacer ${spacerText()}" },
        airGapMm?.let { "air gap ${mm(it)}" } ?: "air gap not measured", if (ring.isBlank()) "" else "ring: $ring", note,
    ).filter { it.isNotBlank() }.joinToString(" · ")

    /**
     * Rows for the session CSV. All of them each time, so that an entry can also be taken out again.
     * [driveMs]: noted later, for the drive in the log that began then; without it, for what is recorded now.
     */
    fun rows(timeMs: Long, driveMs: Long? = null): List<String> =
        values().map { (name, value, unit) -> SessionLogger.formatRow(timeMs, Source.SYS, driveMs?.toString().orEmpty(), PREFIX + name, "", value, unit) }

    private fun values() = listOf(
        Triple("sensor", sensor, ""), Triple("spacer", spacerMm?.toString().orEmpty(), "mm"), Triple("air_gap", airGapMm?.toString().orEmpty(), "mm"),
        Triple("ring", ring, ""), Triple("note", note, ""),
    )

    companion object {
        const val PREFIX = "setup_"

        /** "1.6 mm", "1.05 mm": as exact as it was measured. */
        fun mm(v: Double): String = numberShown(v, "mm", 3).trimEnd('0').trimEnd('.') + " " + unitShown("mm")

        /** The setup noted in a log, or an empty one. */
        fun read(log: String): Setup {
            val v = HashMap<String, String>()
            for (l in log.lineSequence()) {
                if (",${Source.SYS},,$PREFIX" !in l) continue
                val f = LogReader.splitCsv(l.trimEnd('\r'))
                if (f.size > 5 && f[3].startsWith(PREFIX)) v[f[3].removePrefix(PREFIX)] = f[5]
            }
            return of(v)
        }

        /** From the values of the rows, by their names without [PREFIX]. */
        fun of(v: Map<String, String>) = Setup(v["sensor"].orEmpty(), v["spacer"]?.toDoubleOrNull(), v["air_gap"]?.toDoubleOrNull(), v["ring"].orEmpty(), v["note"].orEmpty())
    }
}
