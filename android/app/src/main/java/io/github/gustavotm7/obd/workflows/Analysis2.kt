package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.history.Measure
import io.github.gustavotm7.obd.util.differenceShown
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.rangeShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.wheels.DriveReport
import io.github.gustavotm7.obd.wheels.FaultSummary
import io.github.gustavotm7.obd.wheels.Setup
import java.util.Locale
import kotlin.math.abs

/** Key on, engine off readings, averaged. Null = not supported or not read. */
data class KoeoReadings(
    val rpm: Double?, val ect: Double?, val iat: Double?, val ambient: Double?,
    val map: Double?, val baro: Double?, val tps: Double?, val maf: Double?,
)

/**
 * Sensor plausibility with the key on and the engine off. After a long cold soak, every
 * temperature sensor sees the same air temperature and the manifold sees atmospheric pressure,
 * so sensors can be checked against each other.
 */
object SensorSanity {
    fun evaluate(r: KoeoReadings): List<Finding> {
        val out = mutableListOf<Finding>()
        if ((r.rpm ?: 0.0) > 100) {
            return listOf(Finding(Severity.WARN, "The engine is running", "Switch the engine off, leave the ignition on, and run the check again."))
        }
        // Pressure: MAP must equal barometric pressure with the engine stopped.
        if (r.map != null && r.baro != null) {
            val d = r.map - r.baro
            out += if (abs(d) <= 3) Finding(Severity.OK, "MAP ${shown(r.map, "kPa")} matches barometric ${shown(r.baro, "kPa")}")
            else Finding(Severity.BAD, "MAP ${shown(r.map, "kPa")} vs barometric ${shown(r.baro, "kPa")}", "With the engine off they must agree within ±${shown(3.0, "kPa")}: check the MAP sensor, its hose and reference voltage.")
        } else if (r.map != null) {
            out += Finding(Severity.INFO, "MAP ${shown(r.map, "kPa")} (no barometric PID to compare; expect ~${numberShown(85.0, "kPa")}–${shown(103.0, "kPa")} depending on altitude)")
        }
        // Temperatures: implausible values first.
        listOfNotNull(r.ect?.let { "Coolant" to it }, r.iat?.let { "Intake air" to it }, r.ambient?.let { "Ambient" to it }).forEach { (n, v) ->
            if (v <= -39 || v >= 140) out += Finding(Severity.BAD, "$n reads ${shown(v, "°C")}", "At the end of the sensor's range: open or short circuit.")
        }
        val ect = r.ect
        val iat = r.iat
        if (ect != null && iat != null) {
            if (ect > 45) {
                out += Finding(Severity.INFO, "Engine not cold (coolant ${shown(ect, "°C")}): temperature comparison skipped", "Run it after the car has stood for 6 h or more.")
            } else {
                val temps = listOfNotNull("Coolant" to ect, "Intake air" to iat, r.ambient?.let { "Ambient" to it })
                val spread = temps.maxOf { it.second } - temps.minOf { it.second }
                out += if (spread <= 5) {
                    Finding(Severity.OK, "Temperature sensors agree", temps.joinToString(", ") { "${it.first} ${shown(it.second, "°C")}" })
                } else {
                    // With three sensors, the odd one out is the suspect.
                    val suspect = if (temps.size == 3) temps.maxByOrNull { t -> temps.filter { it != t }.sumOf { abs(it.second - t.second) } }?.first else null
                    Finding(
                        Severity.WARN, "Temperature sensors differ by ${differenceShown(spread, "°C")}",
                        temps.joinToString(", ") { "${it.first} ${shown(it.second, "°C")}" } +
                            (suspect?.let { ". $it is the odd one out." } ?: ". After a cold soak they should agree within ${differenceShown(5.0, "°C")}."),
                    )
                }
            }
        }
        r.tps?.let {
            out += if (it <= 25) Finding(Severity.OK, "Throttle ${f1(it)} % with the pedal released")
            else Finding(Severity.WARN, "Throttle ${f1(it)} % with the pedal released", "Expected a closed or rest position: check the pedal/throttle sensor and that the pedal was not pressed.")
        }
        r.maf?.let {
            out += if (it <= 1.0) Finding(Severity.OK, "MAF ${f2(it)} g/s with the engine off")
            else Finding(Severity.WARN, "MAF reads ${f2(it)} g/s with no air flowing", "A contaminated or failing MAF sensor reads an offset.")
        }
        if (out.isEmpty()) out += Finding(Severity.INFO, "No sensor data to compare")
        else if (out.all { it.severity == Severity.OK }) out.add(0, Finding(Severity.OK, "The sensors agree"))
        return out.sorted()
    }
}

/** Coolant temperature over time, seconds from start. */
data class TempSample(val tS: Double, val ect: Double)

/**
 * Warm-up / thermostat (P0128). A healthy engine rises steadily until the thermostat opens
 * (~80–95 °C) and then holds. A thermostat stuck open lets coolant flow through the radiator from
 * cold: the temperature flattens out well below that.
 */
object WarmUpAnalysis {
    /** Only from cold: half warm it says nothing. */
    fun minutesTo80(s: List<TempSample>): Double? =
        s.firstOrNull()?.takeIf { it.ect <= 40 }?.let { start -> s.firstOrNull { it.ect >= 80 }?.let { (it.tS - start.tS) / 60 } }

    fun evaluate(s: List<TempSample>): List<Finding> {
        if (s.size < 5) return listOf(Finding(Severity.WARN, "Not enough data", "Record for at least a few minutes from a cold start."))
        val out = mutableListOf<Finding>()
        val start = s.first()
        val max = s.maxOf { it.ect }
        val dur = s.last().tS - start.tS
        out += Finding(Severity.INFO, "Coolant ${numberShown(start.ect, "°C")} → ${shown(s.last().ect, "°C")} in ${f0(dur / 60)} min (max ${shown(max, "°C")})")
        if (start.ect > 50) out += Finding(Severity.WARN, "Started warm (${shown(start.ect, "°C")})", "For a thermostat test, start with the engine cold.")
        if (max > 110) out += Finding(Severity.BAD, "Overheating: ${shown(max, "°C")}", "Stop and check coolant level, fan, water pump and head gasket.")

        val warm = shown(80.0, "°C")
        val to80 = s.firstOrNull { it.ect >= 80 }?.let { it.tS - start.tS }
        // Plateau: the last 3 minutes rose less than 1 °C while still below 75 °C.
        val last3 = s.filter { it.tS >= s.last().tS - 180 }
        val plateau = dur >= 300 && last3.size >= 3 && last3.last().ect - last3.first().ect < 1.0 && s.last().ect < 75
        out += when {
            plateau -> Finding(
                Severity.BAD, "Temperature stalls at ${shown(s.last().ect, "°C")}: thermostat stuck open",
                "The coolant stopped rising well below the thermostat's opening temperature. Replace the thermostat (and check the gauge sensor reads the same).",
            )
            to80 != null && to80 <= 15 * 60 -> Finding(Severity.OK, "Reached $warm in ${f1(to80 / 60)} min")
            to80 != null -> Finding(Severity.WARN, "Slow warm-up: $warm after ${f1(to80 / 60)} min", "Can be a thermostat opening early, or a long idle in cold weather. Repeat while driving.")
            dur < 10 * 60 -> Finding(Severity.INFO, "Not warm yet after ${f0(dur / 60)} min", "Keep recording until $warm, or 15 min of driving.")
            else -> Finding(Severity.WARN, "Did not reach $warm in ${f0(dur / 60)} min", "Likely a thermostat stuck open; confirm with a longer drive.")
        }
        return out.sorted()
    }
}

/** One sample during a pull. Pressures kPa, temperatures °C. */
data class PullSample(
    val tS: Double, val rpm: Double, val map: Double, val baro: Double, val iat: Double?,
    val timing: Double?, val tps: Double?, val lambda: Double?, val cv: Double?,
)

/** Full-throttle pull on a turbo engine: boost, spool, taper, heat soak, timing, mixture. */
object PullAnalysis {
    private fun fullThrottle(s: List<PullSample>) = s.filter { (it.tps ?: 0.0) >= 70 }

    /** In two readings in a row: a single one can be the moment before the mixture is enriched. */
    private fun leanest(boosted: List<PullSample>): Double? = boosted.takeIf { it.size >= 2 }?.zipWithNext { a, b -> minOf(a.lambda!!, b.lambda!!) }?.max()

    private fun boosted(wot: List<PullSample>) = wot.filter { (it.map - it.baro) / 100 > 0.3 && it.lambda != null }

    fun values(s: List<PullSample>): Map<Measure, Double?> {
        val wot = fullThrottle(s)
        if (wot.size < 5) return emptyMap()
        val peak = wot.maxOf { (it.map - it.baro) / 100 }
        // Without boost there is no "by which engine speed".
        return mapOf(
            Measure.BOOST to peak, Measure.BOOST_RPM to if (peak > 0.2) wot.first { (it.map - it.baro) / 100 >= 0.9 * peak }.rpm else null,
            Measure.LAMBDA_BOOST to leanest(boosted(wot)), Measure.POWER to wot.mapNotNull { it.cv }.maxOrNull(),
        )
    }

    fun evaluate(s: List<PullSample>): List<Finding> {
        val wot = fullThrottle(s)
        if (wot.size < 5) return listOf(Finding(Severity.WARN, "No full-throttle pull recorded", "Floor it in 3rd gear from ~2,000 rpm to near the limiter while recording."))
        val out = mutableListOf<Finding>()
        fun boost(x: PullSample) = (x.map - x.baro) / 100
        val peak = wot.maxBy { boost(it) }
        val peakBar = boost(peak)
        wot.firstOrNull { boost(it) >= 0.9 * peakBar }?.let { out += Finding(Severity.INFO, "90 % of peak boost by ${f0(it.rpm)} rpm") }
        val end = wot.last()
        val taper = if (peakBar > 0.2) (peakBar - boost(end)) / peakBar else 0.0
        if (taper > 0.3) out += Finding(Severity.INFO, "Boost tapers to ${shown(boost(end), "bar")} by ${f0(end.rpm)} rpm", "Normal for many small turbos; a sharp drop can also mean a boost leak or a protective limit.")
        wot.mapNotNull { it.cv }.maxOrNull()?.let { out += Finding(Severity.INFO, "Power ≈ ${shown(it, "CV")} (estimate from air flow)") }

        // Mixture: under boost the engine should run rich. Lean under boost is the dangerous case.
        leanest(boosted(wot))?.let { leanest ->
            out += if (leanest > 0.85) Finding(Severity.BAD, "Lean under boost: λ up to ${f2(leanest)}", "Under boost λ should be ~0.75–0.82. Check fuel pressure, injectors, and for a boost leak after the MAF. Stop pulls until fixed.")
            else Finding(Severity.OK, "Mixture rich under boost (λ ≤ ${f2(leanest)})")
        }
        // Timing: a fast drop while RPM rises suggests knock retard.
        val neighbours = wot.zipWithNext().filter { (a, b) -> a.timing != null && b.timing != null && b.tS - a.tS <= 0.6 }
        val drops = neighbours.filter { (a, b) -> a.timing!! - b.timing!! >= 4 }
        out += if (drops.isEmpty() && neighbours.size < 4) Finding(Severity.INFO, "The timing was not read often enough to see sudden drops")
        else if (drops.isNotEmpty()) Finding(Severity.WARN, "Timing pulled ${f0(drops.maxOf { it.first.timing!! - it.second.timing!! })}° suddenly at ${f0(drops.first().second.rpm)} rpm", "A sudden drop at full throttle is usually knock retard: fuel quality, heat soak, or too much boost.")
        else Finding(Severity.OK, "No sudden timing drops")
        // Heat soak
        val iats = wot.mapNotNull { it.iat }
        if (iats.size >= 2) {
            val rise = iats.last() - iats.first()
            out += if (rise > 15) Finding(Severity.WARN, "Intake air rose ${differenceShown(rise, "°C")} during the pull", "Intercooler heat soak: let it cool and compare runs at the same IAT.")
            else Finding(Severity.OK, "Intake air ${numberShown(iats.first(), "°C")} → ${shown(iats.last(), "°C")}")
        }
        val fine = out.none { it.severity == Severity.BAD || it.severity == Severity.WARN }
        out.add(0, Finding(if (fine) Severity.OK else Severity.INFO, "Peak boost ${shown(peakBar, "bar")} at ${f0(peak.rpm)} rpm"))
        return out.sorted()
    }
}

/** Generic hints for completing each readiness monitor. Makers' exact drive cycles differ. */
object DriveCycleHints {
    fun hint(monitor: String): String = when {
        monitor.startsWith("Catalyst") || monitor.startsWith("Heated catalyst") -> "Steady ${rangeShown(60, 90, "km/h")} for 5+ min, then a few gentle decelerations"
        monitor.startsWith("O2 sensor heater") -> "Cold start, then idle 2 min"
        monitor.startsWith("O2 sensor") -> "Steady cruise, then idle 1–2 min"
        monitor.startsWith("Evaporative") -> "Cold start after 8 h parked, fuel tank 15–85 %; often needs two days"
        monitor.startsWith("EGR") -> "Decelerations from ${rangeShown(70, 90, "km/h")} with the throttle closed"
        monitor.startsWith("Secondary air") -> "Cold start, idle 2–3 min"
        else -> "Normal mixed driving"
    }
}

/** The Genesis' rear sensors. */
internal val GAP_AND_BOLT: String
    get() = "air gap ${numberShown(0.5, "mm")}–${shown(1.5, "mm")}, bolt ${numberShown(6.9, "N·m", 1)}–${shown(10.8, "N·m", 1)}"

/** What was recorded of the rear left wheel on a drive that should bring the fault back, or show that it is gone. */
class WheelDrive(
    /** One per fault, at whatever speed. */
    val faults: List<FaultSummary>,
    val fastKm: Double,
    val recordedS: Double,
    val missedS: Double = 0.0,
    val rlRr: Double? = null,
    /** The drive says nothing about a fault that comes at speed ([DriveReport.tooShort]). */
    val tooShort: String? = null,
    /** Why the recording ended by itself. */
    val endedBy: String? = null,
    /** "The RL ring has an uneven gap", and what that means ([DriveReport.ringResult], [DriveReport.ringDetail]). */
    val ringResult: String? = null,
    val ringDetail: String = "",
    val ringHealthy: Boolean = false,
    /** The codes were cleared before the drive. */
    val cleared: Boolean = false,
    /** The ABS codes after the drive with their status; null when they could not be read. */
    val codes: List<Pair<String, String>>? = null,
    /** Ticked in the inspection. */
    val problems: List<String> = emptyList(),
    val setup: Setup = Setup(),
)

/**
 * Drive for a wheel speed sensor fault (C1207 on the Genesis). Two results that say nothing about each other: did the
 * fault come, and is the tone ring whole? With a bad ring nothing is fixed, however long it goes without a fault.
 */
object WheelDriveAnalysis {
    /** What the Genesis' ABS stores about the rear left sensor: open or short circuit, and an implausible signal. */
    private val SENSOR_CODES = setOf("C1206", "C1207")

    private const val RING = "The ring is part of the rear axle on this car (47 teeth; rear left with manual gearbox: Hyundai 49600-2M400)."
    private val AIR_GAP_MM = 0.5..1.5 // shop manual

    /** Where to look when the ring's signal does not tell, most likely first. */
    private fun where(s: Setup): String {
        val gap = s.airGapMm
        return when {
            gap == null -> "Measure the air gap from sensor to ring and note it in the setup (shop manual: ${numberShown(0.5, "mm")}–${shown(1.5, "mm")}). "
            gap !in AIR_GAP_MM -> "The air gap you measured, ${Setup.mm(gap)}, is outside the shop manual's ${numberShown(0.5, "mm")}–${shown(1.5, "mm")}: put that right first. "
            else -> "The air gap you measured, ${Setup.mm(gap)}, is right: suspect the tone ring. "
        } + "Look at every tooth through the sensor hole while the hub turns one full turn: a crack, packed rust, uneven spacing? Then bearing play, connector and wiring, and the ABS module last. $RING"
    }

    fun evaluate(d: WheelDrive): List<Finding> {
        val out = mutableListOf<Finding>()
        val fast = shown(DriveReport.FAST_KMH, "km/h")
        val back = d.codes?.map { it.first }?.firstOrNull { d.cleared && it in SENSOR_CODES }
        val ring = d.ringResult
        d.problems.forEach { out += Finding(Severity.WARN, "Inspection: $it") }
        // Time alone proves nothing: the faults came after a certain way, not after a certain time.
        val open = listOfNotNull(
            d.tooShort?.let { "$it (needs ${shown(DriveReport.NEEDED_KM, "km", 0)})" },
            when {
                d.rlRr == null -> "Not enough straight road to compare left and right"
                d.rlRr !in 0.99..1.01 -> "Left / right is %.3f on straights (needs 0.99 to 1.01)".format(Locale.US, d.rlRr)
                else -> null
            },
            when {
                d.codes == null -> "The ABS codes could not be read"
                !d.cleared -> "The codes were not cleared before"
                else -> null
            },
        ).joinToString("") { "$it. " }.trim()
        when {
            d.faults.isNotEmpty() || back != null -> {
                val came = d.faults.mapNotNull { it.since }.joinToString("") { "It came ${it.text()}. " }
                val title = if (d.faults.isEmpty()) "The fault came back: $back is stored again" else
                    "RL fault reproduced at ${d.faults.joinToString { f -> f.speedKmh?.let { numberShown(it, "km/h") } ?: "?" }} ${unitShown("km/h")}"
                out += Finding(Severity.BAD, title, (if (d.faults.isEmpty()) "The recording did not see when. " else came) + if (ring == null) where(d.setup) else "The ring explains it, see below.")
                if (ring != null) out += Finding(Severity.BAD, ring.replaceFirstChar(Char::uppercase), "${d.ringDetail} $RING")
            }
            ring != null -> out += Finding(Severity.BAD, "No fault this drive, but $ring. Not fixed.", listOf(d.ringDetail, RING, d.tooShort?.let { "$it." } ?: "").filter { it.isNotEmpty() }.joinToString(" "))
            open.isNotEmpty() -> out += Finding(Severity.WARN, "No fault, but not proven fixed", open)
            else -> out += Finding(Severity.OK, "No fault in ${shown(d.fastKm, "km", 1)} above $fast: this looks fixed", "No C1207 after the drive, and left / right is %.3f on straights.".format(Locale.US, d.rlRr ?: 0.0))
        }
        if (ring == null && d.ringHealthy) out += Finding(Severity.OK, "The RL ring is healthy", "Its teeth are evenly spaced over the whole turn. This says nothing about the air gap.")
        if (d.endedBy != null) out += Finding(Severity.WARN, "The recording ended by itself", "${d.endedBy}. What came after it was not recorded.")
        if (d.missedS >= 30) out += Finding(Severity.WARN, "${lasted(d.missedS)} in between not recorded", "The adapter, the connection or the phone was away for that long.")
        d.codes?.filter { it.first != back || d.faults.isNotEmpty() }?.forEach { (code, status) -> out += Finding(Severity.WARN, "ABS code $code", status) }
        out += Finding(Severity.INFO, "${lasted(d.recordedS)} recorded", if (d.setup.isEmpty) "" else "Setup: ${d.setup.text()}")
        return out.sorted()
    }

    /** "45 s", "12 min". */
    internal fun lasted(s: Double) = if (s < 120) "${f0(s)} s" else "${f0(s / 60)} min"
}
