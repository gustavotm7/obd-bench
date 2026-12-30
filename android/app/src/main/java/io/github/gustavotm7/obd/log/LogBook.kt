package io.github.gustavotm7.obd.log

import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.workflows.Severity
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * What happened in a session, from its log: the thousands of rows as a list of events that a person can read. The
 * log says everything, this says what counts: connections, codes, tests with their results, drives, repairs, trouble.
 */
object LogBook {
    enum class Kind { CONNECTION, CODES, CLEAR, TEST, DRIVE, NOTE, TROUBLE }

    /** [severity]: null where nothing is judged. */
    data class Event(val timeMs: Long, val kind: Kind, val title: String, val details: List<String> = emptyList(), val severity: Severity? = null)

    /** [codes]: what every ECU had when it was read last. */
    data class Session(val startMs: Long, val endMs: Long, val app: String, val adapter: String?, val rows: Int, val frames: Int, val events: List<Event>, val codes: Event? = null) {
        /** Whether a car was there, or at least something happened. */
        val empty: Boolean get() = events.none { it.kind != Kind.TROUBLE }

        /** The session in up to [most] lines: the results of the tests, worst first, then the codes as they were read last. */
        fun headline(most: Int = 3): List<Event> {
            val results = events.filter { it.kind == Kind.TEST }.sortedByDescending { it.severity?.ordinal ?: 0 }
            val drives = if (results.isEmpty()) events.filter { it.kind == Kind.DRIVE } else emptyList()
            return (results.take(most - 1) + drives.takeLast(1) + listOfNotNull(codes)).take(most)
        }
    }

    private val known = ConcurrentHashMap<String, Pair<Long, Session>>()

    /** Reads a file once; again only if it has grown. */
    fun of(f: File): Session? {
        val size = f.length()
        known[f.path]?.takeIf { it.first == size }?.let { return it.second }
        return runCatching { f.useLines(block = ::read) }.getOrNull()?.also { known[f.path] = size to it }
    }

    /** One reading of codes, over all ECUs that were asked. */
    private class Reading(val timeMs: Long) {
        /** By request ID: its codes, or null if it could not be read. */
        val ecus = LinkedHashMap<String, List<String>?>()
    }

    private const val ENGINE = "ENGINE"
    private val OTHER = Regex(" · ([0-9A-F]{3}|[0-9A-F]{8}): (NOT READ [^\\[]*)?\\[([^]]*)]")
    private val CODE = Regex("\\b[PCBU][0-9A-F]{4}\\b")

    fun read(lines: Sequence<String>): Session? {
        val names = HashMap(mapOf(ENGINE to "Engine"))
        val out = mutableListOf<Pair<Event, Reading?>>()
        var first = 0L
        var last = 0L
        var rows = 0
        var frames = 0
        var app = ""
        var adapter: String? = null
        var reading: Reading? = null
        var before: Map<String, List<String>?> = emptyMap()
        val latest = LinkedHashMap<String, List<String>?>()
        var latestAt = 0L
        var was = ""
        var drive: MutableList<Pair<String, String>>? = null
        var test: Event? = null
        var cancelled = 0L

        fun add(e: Event) { out += e to null }
        fun endReading() {
            val r = reading ?: return
            reading = null
            // The same again says nothing new.
            val new = r.ecus.any { (k, v) -> k !in before || !same(before[k], v) }
            // The module itself does not say how the engine's codes are stored: what is known stays.
            for ((k, v) in r.ecus) if (k !in before || !same(before[k], v) || v?.any { ' ' in it } == true) before = before + (k to v)
            // An ECU that was not reached for once keeps what was read before.
            for (k in r.ecus.keys) if (before[k] != null || k !in latest) latest[k] = before[k]
            latestAt = r.timeMs
            if (!new) return
            out += Event(r.timeMs, Kind.CODES, "") to r
        }
        fun endTest() { test?.let(::add); test = null }

        for (l in lines) {
            val t = l.substringBefore(',').toLongOrNull() ?: continue
            if (first == 0L) first = t
            last = maxOf(last, t)
            rows++
            val source = l.substringAfter(',').substringBefore(',')
            if (source == Source.CAN) { frames++; continue }
            if (source != Source.SYS && source != Source.DIAG && source != Source.REPORT) continue
            val f = LogReader.splitCsv(l)
            if (f.size < 6) continue
            val (id, name, raw, value) = f.subList(2, 6)
            reading?.let { if (t - it.timeMs > 60_000) endReading() }
            if (test != null && !(source == Source.REPORT && name.startsWith("workflow "))) endTest()
            // Older versions read the ABS by itself.
            if (name.startsWith("abs_")) names.putIfAbsent(id, "ABS / ESC")
            when {
                source == Source.DIAG && (name == "codes" || name == "module_read" || name == "abs_read") -> {
                    val r = reading ?: Reading(t).also { reading = it }
                    val own = if (name == "codes") value.substringBefore(" · ") else value
                    val key = if (name == "codes" || id == "7E0" || id == "18DA10F1") ENGINE else id
                    val codes = CODE.findAll(own).map { it.value }.distinct().toList()
                    // The engine's codes come twice, over OBD-II with how they are stored, and from the module itself.
                    if (key != ENGINE || name == "codes" || key !in r.ecus) r.ecus[key] = if (value.startsWith("FAILED") || value.startsWith("NOT READ") && codes.isEmpty()) null else if (name == "codes") stored(own, codes) else codes
                    // The gearbox and others that answer over OBD-II, by the ID of their reply.
                    if (name == "codes") OTHER.findAll(value).forEach { m ->
                        val k = Ecus.requestFor(m.groupValues[1]) ?: return@forEach
                        val c = CODE.findAll(m.groupValues[3]).map { it.value }.toList()
                        r.ecus[k] = if (m.groupValues[2].isNotEmpty() && c.isEmpty()) null else c
                    }
                }
                source == Source.DIAG && (name == "module_clear" || name == "abs_clear") -> { endReading(); add(cleared(t, names[id] ?: id, value.startsWith("Codes cleared"), value.removePrefix("FAILED "), was)) }
                source == Source.DIAG && name == "clear_codes" -> { endReading(); add(cleared(t, "Engine", value.endsWith(" cleared"), value.substringAfter("not confirmed").removePrefix(": "), was)) }
                source == Source.DIAG && name == "freeze_frames" && raw.isEmpty() && value.isNotEmpty() -> {
                    endReading()
                    val i = out.indexOfLast { (_, r) -> !r?.ecus?.get(ENGINE).isNullOrEmpty() }
                    if (i >= 0) out[i] = out[i].let { (e, r) -> e.copy(details = listOf("Freeze frame " + value.removePrefix("#0 "))) to r }
                }
                source == Source.DIAG -> {}
                source == Source.REPORT && name == "codes before clearing" -> {
                    endReading()
                    was = value
                    if (id != ENGINE) names.putIfAbsent(id, value.substringBefore(": "))
                }
                source == Source.REPORT && name.startsWith("workflow ") -> {
                    endReading()
                    val parts = value.split(" | ")
                    val now = test
                    if (now == null || now.title.substringBefore(": ") != name.removePrefix("workflow ")) {
                        endTest()
                        // Older versions wrote the text behind a dash.
                        test = Event(t, Kind.TEST, name.removePrefix("workflow ") + ": " + parts[0].substringBefore(" — "), listOfNotNull(parts[0].substringAfter(" — ", "").ifEmpty { null }) + parts.drop(1).map { it.trim() }, severity(raw))
                    } else {
                        test = now.copy(details = now.details + parts.map { it.trim() })
                    }
                }
                source == Source.REPORT && id.isNotEmpty() && name == "Start" -> drive = mutableListOf()
                source == Source.REPORT && drive != null && name == "Verdict" -> {
                    val d = drive.orEmpty()
                    drive = null
                    val way = d.firstOrNull { it.first == "Distance" }?.second.orEmpty()
                    // The page was opened and closed again: that is no drive.
                    if (!way.startsWith("0.00 ") || "fault(s)" in value) add(
                        Event(t, Kind.DRIVE, "Drive, ${way.substringBefore(" (")}: ${value.substringBefore(". ")}", listOf(value) + d.map { "${it.first}: ${it.second}" }, if ("fault(s)" in value || "Not fixed" in value) Severity.BAD else null),
                    )
                }
                source == Source.REPORT -> drive?.add(name to value)
                name == "app_start" -> app = raw.substringBefore(' ')
                name == "module_scan_done" -> {
                    Regex("(\\S+):(.+?)(?= [0-9A-F]{3,8}:|$)").findAll(raw).forEach { m -> names[m.groupValues[1]] = m.groupValues[2] }
                    endReading()
                }
                name == "connect" -> { endReading(); adapter = raw.substringBefore(" (") }
                name == "ready" -> add(Event(t, Kind.CONNECTION, "Connected: ${adapter ?: raw}", listOf(listOf(raw, value).filter { it.isNotBlank() }.joinToString(" · "))))
                name == "connect_cancelled" -> cancelled = t
                name == "connect_failed" -> if (t - cancelled > 1000) add(Event(t, Kind.TROUBLE, "No connection", listOf(raw), Severity.WARN))
                name == "link_lost" -> { endReading(); before = emptyMap(); add(Event(t, Kind.TROUBLE, "Connection lost", emptyList(), Severity.WARN)) }
                name == "wheel_monitor_error" -> add(Event(t, Kind.TROUBLE, "The wheel recording ended by itself", listOf(raw), Severity.WARN))
                name == "workflow_start" -> endReading()
                name == "workflow_error" -> add(Event(t, Kind.TROUBLE, "$raw stopped", listOf(value), Severity.WARN))
                name == "workflow_cancelled" -> add(Event(t, Kind.NOTE, "Test given up after $value s", listOf("At: $raw")))
                name == "rating" -> add(Event(t, Kind.NOTE, "You said: $value", listOf(raw).filter { it.isNotEmpty() }))
                name == "repair" -> add(Event(t, Kind.NOTE, "Repair: $value"))
                name == "repair_outcome" -> add(Event(t, Kind.NOTE, "$raw: $value"))
            }
        }
        endTest()
        endReading()
        if (rows == 0) return null
        return Session(first, last, app, adapter, rows, frames, out.map { (e, r) -> if (r == null) e else codes(e, r.ecus, names) }.sortedBy { it.timeMs },
            latest.takeIf { it.isNotEmpty() }?.let { codes(Event(latestAt, Kind.CODES, ""), it, names) })
    }

    /** The same codes; how they are stored counts only where both say it. */
    private fun same(a: List<String>?, b: List<String>?): Boolean {
        if (a == null || b == null) return a == b
        fun bare(l: List<String>) = l.map { it.substringBefore(' ') }.toSet()
        return bare(a) == bare(b) && (a.none { ' ' in it } || b.none { ' ' in it } || a.toSet() == b.toSet())
    }

    private fun codes(e: Event, ecus: Map<String, List<String>?>, names: Map<String, String>): Event {
        fun name(id: String) = names[id]?.removeSuffix(" (ECM)") ?: "ECU $id"
        val with = ecus.filter { !it.value.isNullOrEmpty() }
        val fine = ecus.filter { it.value?.isEmpty() == true }.keys.map(::name)
        val unread = ecus.filter { it.value == null }.keys.map(::name)
        val title = if (with.isEmpty()) (if (fine.isEmpty()) "Codes could not be read" else "No codes: ${fine.joinToString()}")
            else "Codes: " + with.entries.joinToString(" · ") { (id, c) -> "${name(id)} ${c!!.joinToString { it.substringBefore(' ') }}" }
        return e.copy(
            title = title, severity = if (with.isNotEmpty()) Severity.BAD else if (fine.isEmpty()) Severity.WARN else Severity.OK,
            details = with.map { (id, c) -> "${name(id)}: ${c!!.joinToString()}" } + listOfNotNull(
                fine.takeIf { it.isNotEmpty() && with.isNotEmpty() }?.let { "No codes: ${it.joinToString()}" }, unread.takeIf { it.isNotEmpty() }?.let { "Could not be read: ${it.joinToString()}" },
            ) + e.details,
        )
    }

    /** "stored [P0420] pending [P0420, P050B]" as "P0420 (stored, pending)", "P050B (pending)". */
    private fun stored(value: String, codes: List<String>): List<String> {
        val by = Regex("(\\w+) \\[([^]]*)]").findAll(value).map { it.groupValues[1] to it.groupValues[2] }.toList()
        return codes.map { c -> "$c (${by.filter { c in it.second }.joinToString { it.first }})" }
    }

    private fun cleared(t: Long, ecu: String, ok: Boolean, why: String, was: String) =
        Event(t, Kind.CLEAR, if (ok) "$ecu cleared" else "$ecu not cleared", listOfNotNull(why.takeIf { !ok && it.isNotBlank() }, was.takeIf { it.startsWith(ecu) && !it.endsWith(": none read") }?.let { "Before: ${it.substringAfter(": ")}" }), if (ok) null else Severity.WARN)

    private fun severity(s: String) = Severity.entries.firstOrNull { it.name == s }
}
