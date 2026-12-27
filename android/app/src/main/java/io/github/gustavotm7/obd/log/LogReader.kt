package io.github.gustavotm7.obd.log

import io.github.gustavotm7.obd.track.Fix
import io.github.gustavotm7.obd.wheels.Setup
import java.io.File

/**
 * One recorded wheel frame: time in ms (from the log) and its data bytes. [startsWindow]: the first one after the
 * adapter was told to listen again, where the log shows it. An hour of driving is 180,000 of them, so the bytes
 * are kept as one number.
 */
class RecordedFrame private constructor(val tMs: Long, private val bytes: Long, private val size: Int, val startsWindow: Boolean) {
    constructor(tMs: Long, data: IntArray, startsWindow: Boolean = false) :
        this(tMs, data.foldIndexed(0L) { i, all, b -> all or (b.toLong() shl 8 * i) }, data.size, startsWindow)

    val data: IntArray get() = IntArray(size) { byte(it) }

    /** "F0 09 33": the bytes as text. */
    val raw: String get() {
        val c = CharArray((size * 3 - 1).coerceAtLeast(0)) { ' ' }
        for (i in 0 until size) { c[3 * i] = HEX[byte(i) shr 4]; c[3 * i + 1] = HEX[byte(i) and 15] }
        return String(c)
    }

    fun at(tMs: Long) = RecordedFrame(tMs, bytes, size, startsWindow)

    private fun byte(i: Int) = (bytes ushr 8 * i).toInt() and 0xFF

    private companion object { const val HEX = "0123456789ABCDEF" }
}

/** One drive in a log: its wheel frames (never none), when the ABS codes were cleared until its end, and what was fitted. */
class RecordedDrive(val frames: List<RecordedFrame>, val clears: List<Long>, val setup: Setup) {
    val startMs: Long get() = frames.first().tMs
    val endMs: Long get() = frames.last().tMs
}

/** A log with the drives in it. */
class RecordedLog(val name: String, val drives: List<RecordedDrive>)

/**
 * Reads CAN frames for one ID from a recorded log, in any of these forms:
 * - this app's session CSV (`CAN,4B1,frame,<hex>` rows);
 * - the web tool's CSV (`CAN,4B1,FL_count,<hex>,…` — several rows per frame, which are merged);
 * - the test fixtures' CSV (`id,timestamp_ms,raw_hex`, one row per frame);
 * - plain monitor text, one `4B1 F0 09 33 CD 00 00 00 F9` per line, with no times: frames are then
 *   spaced at [assumedPeriodMs].
 * The CSV columns are found by name, so their order does not matter.
 */
object LogReader {
    /** Without a frame for this long, the next one belongs to another drive. A stop at a light or for fuel is shorter. */
    const val APART_MS = 5 * 60_000L

    private val HEXBYTES = Regex("^(?:[0-9A-Fa-f]{2}\\s*){1,8}$")
    private val FRAME_LINE = Regex("^([0-9A-Fa-f]{3})\\s+((?:[0-9A-Fa-f]{2}\\s*){1,8})$")

    /** All frames of a log, whatever drive they belong to. */
    fun readFrames(text: String, id: String = "4B1", assumedPeriodMs: Long = 20): List<RecordedFrame> =
        readDrives(text.lineSequence(), id, assumedPeriodMs = assumedPeriodMs).flatMap { it.frames }

    /**
     * The drives in a log. One log lasts as long as the app does, so the drive before a repair and the one after it
     * may be in the same. A new drive begins after [APART_MS] without a frame, or with a recording for which something
     * else was fitted. Short stops, and one recording after the other, are one drive.
     * [absRequest]: the ABS module, whose code clears count.
     */
    fun readDrives(lines: Sequence<String>, id: String = "4B1", absRequest: String? = null, assumedPeriodMs: Long = 20): List<RecordedDrive> {
        val rows = lines.map { it.trimEnd('\r') }.filter { it.isNotBlank() }.iterator()
        if (!rows.hasNext()) return emptyList()
        val first = rows.next()
        if ("timestamp_ms" in first && "raw_hex" in first) return readCsv(first, rows, id, absRequest)
        val frames = readPlain(sequenceOf(first) + rows.asSequence(), id, assumedPeriodMs)
        return if (frames.isEmpty()) emptyList() else listOf(RecordedDrive(frames, emptyList(), Setup()))
    }

    /** Whether a log of this app has wheel frames. */
    fun hasFrames(f: File, id: String): Boolean = f.useLines { l -> l.any { ",${Source.CAN},$id," in it } }

    /** A stretch of a log for which one setup holds. */
    private class Part(val setup: MutableMap<String, String> = HashMap()) {
        val frames = ArrayList<RecordedFrame>()
        /** Told to stop: what is noted from now on is meant for the next drive, if there was a note for this one. */
        var stopped = false
        val noted get() = setup.values.any { it.isNotBlank() }
        fun apart(t: Long) = frames.isNotEmpty() && t - frames.last().tMs >= APART_MS
    }

    private fun readCsv(first: String, rows: Iterator<String>, id: String, absRequest: String?): List<RecordedDrive> {
        val header = splitCsv(first)
        val iT = header.indexOf("timestamp_ms")
        val iSrc = header.indexOf("source") // absent in the fixtures: every row is a frame
        val iId = header.indexOf("id")
        val iRaw = header.indexOf("raw_hex")
        if (iT < 0 || iId < 0 || iRaw < 0) return emptyList()
        // Only the web tool writes several rows per frame (one per wheel, named in "name").
        val iName = header.indexOf("name")
        val iValue = header.indexOf("value")
        val parts = mutableListOf(Part())
        val clears = ArrayList<Long>()
        val notedLater = HashMap<Long, MutableMap<String, String>>()
        var note: Pair<String, MutableMap<String, String>>? = null
        var lastRaw: String? = null
        var lastT = Long.MIN_VALUE
        var starts = true
        for (l in rows) {
            val f = splitCsv(l)
            if (f.size <= maxOf(iT, iSrc, iId, iRaw)) continue
            if (iSrc >= 0 && !f[iSrc].equals(Source.CAN, true)) {
                // The app logs each command, and the end of each time that it listened (ATMA).
                if (f[iSrc] == Source.ELM) starts = true
                val t = f[iT].toLongOrNull()
                if (t == null || iName < 0 || f.size <= maxOf(iName, iValue)) continue
                val name = f[iName]
                val part = parts.last()
                when {
                    f[iSrc] == Source.DIAG -> if (f[iId] == absRequest && name.endsWith("_clear") && f[iValue].startsWith("Codes cleared")) clears += t
                    f[iSrc] != Source.SYS -> {}
                    name == "wheel_monitor_start" -> if (part.frames.isNotEmpty()) parts += Part()
                    name == "wheel_monitor_stop" -> part.stopped = true
                    name.startsWith(Setup.PREFIX) -> {
                        // The rows of one note are written together, and stay together.
                        val same = note?.takeIf { (at, _) -> at == f[iT] + f[iId] }?.second
                        val drive = f[iId].toLongOrNull()
                        val of = same ?: when {
                            drive != null -> notedLater.getOrPut(drive) { HashMap() }
                            (part.stopped || part.apart(t)) && part.noted -> Part().also { parts += it }.setup
                            else -> part.setup
                        }
                        note = f[iT] + f[iId] to of
                        of[name.removePrefix(Setup.PREFIX)] = f[iValue]
                    }
                }
                continue
            }
            if (!f[iId].equals(id, true)) continue
            val raw = f[iRaw].trim().uppercase()
            if (!HEXBYTES.matches(raw)) continue
            val t = f[iT].trim().toLongOrNull() ?: continue
            // The same hex within a few ms is then the same frame. This app's own rows are one per frame, also
            // when several equal ones arrive together because the car stands.
            if (iName >= 0 && f[iName] != "frame" && raw == lastRaw && t - lastT <= 5) continue
            // The recording went on, but the car stood, for so long: what is fitted is still what was noted last.
            if (parts.last().apart(t)) parts += Part(HashMap(parts.last().setup))
            parts.last().frames += RecordedFrame(t, bytes(raw), starts && iSrc >= 0)
            starts = false
            lastRaw = raw
            lastT = t
        }
        return drives(parts.filter { it.frames.isNotEmpty() }, clears.sorted(), notedLater)
    }

    /** Puts the parts together that are one drive. */
    private fun drives(parts: List<Part>, clears: List<Long>, notedLater: Map<Long, Map<String, String>>): List<RecordedDrive> {
        val out = ArrayList<Part>()
        for (p in parts) {
            val last = out.lastOrNull()
            if (last != null && !last.apart(p.frames.first().tMs) && (!last.noted || !p.noted || Setup.of(last.setup) == Setup.of(p.setup))) {
                last.frames += p.frames
                if (p.noted) last.setup.putAll(p.setup)
            } else {
                out += p
            }
        }
        return out.map { p -> RecordedDrive(p.frames, clears.filter { it <= p.frames.last().tMs }, Setup.of(notedLater[p.frames.first().tMs] ?: p.setup)) }
    }

    private fun readPlain(lines: Sequence<String>, id: String, periodMs: Long): List<RecordedFrame> {
        var t = 0L
        return lines.mapNotNull { l ->
            val m = FRAME_LINE.matchEntire(l.trim()) ?: return@mapNotNull null
            if (!m.groupValues[1].equals(id, true)) return@mapNotNull null
            RecordedFrame(t, bytes(m.groupValues[2].trim())).also { t += periodMs }
        }.toList()
    }

    private fun bytes(raw: String): IntArray {
        val hex = raw.filterNot { it.isWhitespace() }
        return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    /** Splits one CSV line, honouring double quotes. */
    fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                q && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> q = !q
                c == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    /** Shortens gaps over 2 s (between joined recordings) to 2 s, so a replay does not sit idle. */
    fun compressGaps(f: List<RecordedFrame>): List<RecordedFrame> {
        var shift = 0L
        return f.mapIndexed { i, x ->
            if (i > 0) {
                val gap = x.tMs - f[i - 1].tMs
                if (gap > 2000) shift += gap - 2000
            }
            x.at(x.tMs - shift)
        }
    }

    /** GPS fixes from a session CSV (rows with source GPS, name fix), in time order. */
    fun readGps(text: String): List<Fix> {
        val lines = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        val header = splitCsv(lines.first())
        val iSrc = header.indexOf("source"); val iName = header.indexOf("name")
        val iRaw = header.indexOf("raw_hex"); val iVal = header.indexOf("value")
        if (iSrc < 0 || iName < 0 || iRaw < 0) return emptyList()
        return lines.drop(1).mapNotNull { l ->
            val f = splitCsv(l)
            if (f.size <= maxOf(iSrc, iName, iRaw, iVal) || f[iSrc] != "GPS" || f[iName] != "fix") return@mapNotNull null
            val p = f[iRaw].split(";")
            if (p.size < 5) return@mapNotNull null
            Fix(
                p[4].toDoubleOrNull() ?: return@mapNotNull null,
                p[0].toDoubleOrNull() ?: return@mapNotNull null,
                p[1].toDoubleOrNull() ?: return@mapNotNull null,
                f.getOrNull(iVal)?.toDoubleOrNull(), p[2].toDoubleOrNull(), p[3].toDoubleOrNull(),
            )
        }.sortedBy { it.tMs }
    }
}
