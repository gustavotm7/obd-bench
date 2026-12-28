package io.github.gustavotm7.obd.support

import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.log.Source

/**
 * Takes personal details out of log rows before they go into a problem report: the last six
 * characters of any VIN (the car's own serial number), the position in GPS rows, and half of each
 * Bluetooth address. What is left still identifies the car model and the adapter type.
 */
object Scrub {
    private val VIN = Regex("(?<![A-Za-z0-9])([A-HJ-NPR-Z0-9]{11})([A-HJ-NPR-Z0-9]{6})(?![A-Za-z0-9])")
    private val MAC = Regex("\\b((?:[0-9A-Fa-f]{2}:){3})(?:[0-9A-Fa-f]{2}:){2}[0-9A-Fa-f]{2}\\b")

    private val MAC_WHOLE = Regex("\\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b")
    private const val VIN_GONE = "VIN_REMOVED"

    /** Requests whose raw replies contain a VIN in hex: mode 09 02, UDS 22 F1 90, KWP 1A 90. */
    private val VIN_REQUESTS = setOf("0902", "22F190", "1A90")

    /**
     * For everything else that is shared: no VIN and no Bluetooth address at all, unless the user wants the VIN in
     * it. The rest stays as it is, so that a log can still be analysed.
     */
    fun hide(s: String): String = MAC_WHOLE.replace(VIN.replace(s) { m -> if (looksLikeVin(m.value)) VIN_GONE else m.value }, "BT_ADDRESS_REMOVED")

    /** One CSV row of a session log, as [hide]. */
    fun hideInRow(line: String): String {
        val f = line.split(",", limit = 6)
        // The reply to a request for the VIN has it in hex.
        if (f.size == 6 && VIN_REQUESTS.any { f[3].replace(" ", "").startsWith(it) }) return f.take(4).joinToString(",") + ",$VIN_GONE," + f[5].substringAfterLast('"')
        return hide(line)
    }

    /** The VINs of the demo cars. */
    fun isDemo(vin: String) = DemoCar.entries.any { it.vin == vin }

    private fun looksLikeVin(s: String) = s.any { it.isLetter() } && s.any { it.isDigit() }

    fun text(s: String): String {
        val noVin = VIN.replace(s) { m -> if (looksLikeVin(m.value)) m.groupValues[1] + "XXXXXX" else m.value }
        return MAC.replace(noVin) { it.groupValues[1] + "XX:XX:XX" }
    }

    /** One CSV row of a session log, or null when it must be left out. */
    fun row(line: String): String? {
        val f = line.split(",", limit = 6)
        if (f.size < 5) return text(line)
        val (time, source, id, name) = f
        // Rows with a position: GPS fixes and the lap timer.
        if (source == Source.GPS || source == Source.LAP) return null
        // Raw replies may carry a response-count digit after the request ("09021").
        if (VIN_REQUESTS.any { name.replace(" ", "").startsWith(it) }) return "$time,$source,$id,$name,(VIN reply left out),,"
        return text(line)
    }
}
