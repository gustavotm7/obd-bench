package io.github.gustavotm7.obd.diag

/**
 * Since when each code is there. The car does not say it, but the app knows when it read the code first, and when it
 * last read the same ECU without it: in between it was set.
 */
data class CodeLog(val seen: Map<String, Seen> = emptyMap(), val read: Map<String, Long> = emptyMap()) {
    /** [absentMs]: the last reading without the code; null if there was none before. */
    data class Seen(val firstMs: Long, val absentMs: Long?)

    fun of(ecu: String, code: String): Seen? = seen["$ecu $code"]

    /** An ECU was read at [atMs] and has [codes]. One that is gone and comes back counts as new. */
    fun with(ecu: String, codes: Set<String>, atMs: Long): CodeLog {
        if (atMs <= (read[ecu] ?: 0)) return this
        val now = codes.associate { c -> "$ecu $c" to (seen["$ecu $c"] ?: Seen(atMs, read[ecu])) }
        return CodeLog(seen.filterKeys { !it.startsWith("$ecu ") } + now, read + (ecu to atMs))
    }

    fun encode(): String = (read.map { "read\t${it.key}\t${it.value}" } + seen.map { "code\t${it.key}\t${it.value.firstMs}\t${it.value.absentMs ?: ""}" }).joinToString("\n")

    companion object {
        fun decode(text: String?): CodeLog {
            val rows = text.orEmpty().lines().map { it.split('\t') }
            return CodeLog(
                rows.filter { it[0] == "code" && it.size > 3 }.mapNotNull { f -> f[2].toLongOrNull()?.let { f[1] to Seen(it, f[3].toLongOrNull()) } }.toMap(),
                rows.filter { it[0] == "read" && it.size > 2 }.mapNotNull { f -> f[2].toLongOrNull()?.let { f[1] to it } }.toMap(),
            )
        }
    }
}
