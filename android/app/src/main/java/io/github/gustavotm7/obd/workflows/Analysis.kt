package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlin.math.abs

/** In display order, least important first: results are sorted most important first. */
enum class Severity { INFO, OK, WARN, BAD }

/** A measured value beside its limit. [ok]: within it; null where there is no limit. */
data class Fact(val name: String, val value: String, val spec: String = "", val ok: Boolean? = null)

/** What may be behind a result: how to confirm it, and the repair. */
data class Cause(val name: String, val test: String, val repair: String = "")

/**
 * One conclusion of a workflow, laid out as in a workshop's fault finding: the result, what backs it up, the probable
 * causes in the order to check them, and how to verify the repair. Short: names, values and actions, no lecture.
 */
data class Finding(
    val severity: Severity, val title: String,
    /** One line at most. */
    val detail: String = "",
    val facts: List<Fact> = emptyList(),
    val causes: List<Cause> = emptyList(),
    val verify: String = "",
) {
    /** For sharing. */
    fun text(): String = (
        listOf(title, detail).filter { it.isNotEmpty() } +
            facts.map { f -> "${f.name}: ${f.value}" + if (f.spec.isEmpty()) "" else " (spec ${f.spec})" } +
            (if (causes.isEmpty()) emptyList() else listOf("Probable causes:")) +
            causes.flatMapIndexed { i, c -> listOfNotNull("${i + 1}. ${c.name}", "   Test: ${c.test}", c.repair.takeIf { it.isNotEmpty() }?.let { "   Repair: $it" }) } +
            (if (verify.isEmpty()) emptyList() else listOf("Verify: $verify"))
        ).joinToString("\n    ")
}

/** Worst severity first: the verdict is the first finding. */
fun List<Finding>.sorted(): List<Finding> = sortedByDescending { it.severity.ordinal }

/**
 * Battery and charging, from the adapter's voltage at the OBD socket (ATRV). Thresholds are the
 * usual workshop rules for a 12 V lead-acid battery at about 20 °C.
 */
object BatteryAnalysis {
    private const val LOAD_TEST = "Load test after a full charge: half the CCA for 15 s"
    private fun loadTest() = "$LOAD_TEST, ≥ 9.6 V at ${shown(20.0, "°C")}"

    private fun flat() = listOf(
        Cause("Battery discharged", "Charge fully, let it rest 2 h, repeat"),
        Cause("Battery worn, or a failed cell", loadTest(), "Battery"),
        Cause("Drain with the car off", "Current at the negative post once all ECUs sleep: about 50 mA or less", "The circuit that draws it (pull fuses one by one)"),
    )
    private fun weakCrank() = listOf(
        Cause("Battery weak", loadTest(), "Battery"),
        Cause("Resistance in cables or ground", "Voltage drop while cranking, positive and ground side together: ≤ 0.5 V", "Clean or replace posts, cables, engine ground"),
        Cause("Starter draws too much", "Clamp meter while cranking, against the spec", "Starter"),
    )
    private val notCharging = listOf(
        Cause("Belt slipping", "Belt and tensioner, with loads on", "Belt, tensioner"),
        Cause("Resistance in the charging cable or ground", "Voltage drop under full load, B+ to battery + and case to battery −, together: ≤ 0.5 V", "Clean or replace the cable, renew the ground"),
        Cause("Alternator or regulator", "Multimeter at B+ at 2,000 rpm: below 13.5 V", "Alternator"),
    )
    private val overcharging = listOf(
        Cause("Voltage regulator", "Multimeter at the battery posts: still above 15 V", "Alternator with regulator"),
        Cause("Sense wire or ground", "Voltage drop to the battery posts: close to 0 V", "The wire or its connector"),
    )

    fun evaluate(rest: Double?, crankMin: Double?, idle: Double?, loaded: Double?, supply: ObdService.Supply? = null): List<Finding> {
        val out = mutableListOf<Finding>()
        val drop = if (idle != null && loaded != null) idle - loaded else null
        val low = (idle ?: 99.0) < 13.5 || (loaded ?: 99.0) < 13.0
        val after = "Retest once the charging fault is repaired."
        // The charging comes first: a battery that is not charged is flat, whatever it is worth.
        idle?.let {
            out += when {
                it > 15.0 -> Finding(Severity.BAD, "Charging ${f2(it)} V: too high", causes = overcharging)
                it >= 13.5 -> Finding(Severity.OK, "Charging ${f2(it)} V at idle")
                it >= 13.0 -> Finding(Severity.WARN, "Charging ${f2(it)} V at idle: low", causes = notCharging)
                else -> Finding(Severity.BAD, "Charging ${f2(it)} V at idle: not charging", causes = notCharging)
            }
        }
        if (loaded != null) {
            val causes = if ((idle ?: 99.0) < 13.5) emptyList() else notCharging
            out += when {
                loaded < 13.0 -> Finding(Severity.BAD, "Charging ${f2(loaded)} V with loads on: low", causes = causes)
                drop != null && drop > 0.5 -> Finding(Severity.WARN, "Loads pull charging down ${f2(drop)} V", causes = causes)
                else -> Finding(Severity.OK, "Charging ${f2(loaded)} V with loads on")
            }
        }
        crankMin?.let {
            val causes = if (low) emptyList() else weakCrank()
            out += when {
                it >= 10.0 -> Finding(Severity.OK, "Cranking minimum ${f2(it)} V")
                it >= 9.6 -> Finding(Severity.WARN, "Cranking minimum ${f2(it)} V: marginal", if (low) after else "", causes = causes)
                else -> Finding(Severity.BAD, "Cranking minimum ${f2(it)} V: weak", if (low) after else "", causes = causes)
            }
        }
        rest?.let {
            // A weak crank has the battery among its causes already.
            val causes = if (low || (crankMin ?: 99.0) < 10.0) emptyList() else flat()
            out += when {
                it >= 12.6 -> Finding(Severity.OK, "Resting ${f2(it)} V: fully charged")
                it >= 12.4 -> Finding(Severity.INFO, "Resting ${f2(it)} V: about 75 % charged")
                it >= 12.0 -> Finding(Severity.WARN, "Resting ${f2(it)} V: about 50 % charged", if (low) after else "", causes = causes)
                else -> Finding(Severity.BAD, "Resting ${f2(it)} V: discharged", if (low) after else "", causes = causes)
            }
        }
        if (out.isNotEmpty() && out.all { it.severity == Severity.OK || it.severity == Severity.INFO }) {
            val all = rest != null && crankMin != null && idle != null && loaded != null
            out.add(0, Finding(Severity.OK, if (all) "Battery and charging are fine" else "No problem in what was measured"))
        }
        out += when {
            supply == null -> Finding(Severity.INFO, "Measured at the OBD socket by the adapter", "Not checked against the engine computer. Compare once with a multimeter at the battery posts.")
            supply.lacking > 0 -> Finding(
                Severity.INFO, "The adapter reads ${f1(supply.lacking)} V too low: corrected",
                "Adapter ${f1(supply.adapter)} V, engine computer ${f1(supply.ecu)} V.",
            )
            supply.adapter - supply.ecu > 0.5 -> Finding(
                Severity.WARN, "The adapter and the engine computer differ by ${f1(supply.adapter - supply.ecu)} V",
                "Adapter ${f1(supply.adapter)} V, engine computer ${f1(supply.ecu)} V.",
                causes = listOf(
                    Cause("Adapter reads too high", "Multimeter at the battery posts"),
                    Cause("Supply or ground of the engine computer", "Voltage drop from the battery posts to its plug", "Connector, fuse contact, ground"),
                ),
            )
            else -> Finding(Severity.INFO, "Measured at the OBD socket; the engine computer agrees", "Adapter ${f1(supply.adapter)} V, computer ${f1(supply.ecu)} V.")
        }
        val facts = listOfNotNull(
            rest?.let { Fact("At rest", "${f2(it)} V", "≥ 12.4 V", it >= 12.4) },
            crankMin?.let { Fact("Cranking, lowest", "${f2(it)} V", "≥ 10 V", it >= 10.0) },
            idle?.let { Fact("Charging, idle", "${f2(it)} V", "13.5–15 V", it in 13.5..15.0) },
            loaded?.let { Fact("Charging, loads on", "${f2(it)} V", "≥ 13 V", it >= 13.0 && (drop ?: 0.0) <= 0.5) },
        )
        return out.sorted().mapIndexed { i, f ->
            // What is in order stands in the table already.
            if (i == 0) f.copy(facts = facts, verify = if (f.causes.isEmpty()) "" else "Repeat this test") else if (f.severity == Severity.OK) f.copy(severity = Severity.INFO) else f
        }
    }
}

/** Average trims in one condition. [closed]: the share of them with the ECU correcting by the O2 sensor; null if it does not say. */
data class Trims(val stft: Double, val ltft: Double, val samples: Int, val closed: Double? = null) {
    val total get() = stft + ltft
}

/**
 * Fuel trim diagnosis for lean / rich codes (P0171–P0175). Positive trims mean the ECU is adding
 * fuel (the engine runs lean without it).
 */
object TrimAnalysis {
    private const val LIMIT = 10.0

    /**
     * [maf]: the engine measures its air with a MAF; without one it calculates it from the manifold pressure (MAP), and then
     * other things can be wrong. [noCatalyst]: the owner said so; less back pressure is more air than it was calibrated for.
     */
    fun evaluate(idle: Trims?, cruise: Trims?, maf: Boolean = true, noCatalyst: Boolean = false): List<Finding> {
        val out = mutableListOf<Finding>()
        fun line(name: String, t: Trims) = "$name: STFT ${f1(t.stft)} %, LTFT ${f1(t.ltft)} %, total ${f1(t.total)} %" + (t.closed?.let { ", closed loop ${f0(it * 100)} % of the time" } ?: "")
        idle?.let { out += Finding(Severity.INFO, line("Idle", it)) }
        cruise?.let { out += Finding(Severity.INFO, line("2,500 rpm", it)) }
        if (idle == null || cruise == null) return out.sorted()
        val i = idle.total
        val c = cruise.total
        val facts = listOf(Fact("Idle, total", "%+.1f %%".format(Locale.US, i), "±10 %", abs(i) <= LIMIT), Fact("2,500 rpm, total", "%+.1f %%".format(Locale.US, c), "±10 %", abs(c) <= LIMIT))
        // In open loop the long-term trim is only what was learned some other time.
        val open = listOfNotNull("at idle".takeIf { (idle.closed ?: 1.0) < 0.5 }, "at 2,500 rpm".takeIf { (cruise.closed ?: 1.0) < 0.5 })
        if (open.isNotEmpty()) {
            out += Finding(
                Severity.WARN, "Open loop ${open.joinToString(" and ")}: the trims there are old values",
                facts = facts, verify = "Repeat this test in closed loop",
                causes = listOf(
                    Cause("Engine not warm enough", "Coolant above ${shown(80.0, "°C")}, repeat", "Thermostat, if it does not get there"),
                    Cause("Front O2 sensor or its heater", "Catalyst / O2 test", "Sensor, or its fuse and wire"),
                ),
            )
            return out.sorted()
        }
        fun bad(title: String, vararg causes: Cause?) = Finding(Severity.BAD, title, facts = facts, causes = causes.filterNotNull(), verify = "Clear the codes, repeat: both within ±10 %")
        val pressure = Cause("Fuel pressure too low", "Fuel pressure at idle, at 2,500 rpm and on a road test, against the spec", "Filter, pump or regulator")
        val air = if (maf) Cause("MAF reads too low", "Air filter and ducts, clean the MAF, repeat", "MAF sensor")
            else Cause("MAP or intake air temperature sensor", "Sensors test, engine off and cold", "The sensor that is off")
        val parts = if (maf) null else Cause(
            if (noCatalyst) "More air than calibrated for: no catalyst" else "Exhaust or intake is not original",
            "Steady cruise, Live → Fuel: lambda holds the commanded value", "Original parts",
        )
        out += when {
            abs(i) <= LIMIT && abs(c) <= LIMIT -> Finding(Severity.OK, "Fuel trims normal", facts = facts)
            i > LIMIT && c < i - 5 -> bad(
                "Lean at idle, better at 2,500 rpm: unmetered air",
                Cause("Vacuum leak", "Smoke test: intake gaskets, PCV hose and valve, brake booster hose", "The hose or gasket that leaks"),
                if (maf) Cause("Turbo: diverter or blow-off valve, charge pipe", "Pressure test from the turbo inlet", "Valve, coupler or clamp")
                else Cause("Exhaust leak ahead of the front O2 sensor", "Cold start: listen and feel at manifold and turbo", "Gasket"),
                Cause("Purge valve stuck open", "Pinch its hose at idle: the trim drops", "Purge valve"),
            )
            i > LIMIT && c > LIMIT -> bad(
                "Lean at idle and at 2,500 rpm: fuel delivery" + if (maf) " or MAF" else "",
                pressure, air, Cause("Injectors restricted", "Balance or flow test", "Clean or replace the injectors"), parts,
            )
            // In neutral there is next to no load: this says nothing about what happens on the road.
            c > LIMIT -> if (noCatalyst) bad("Lean at 2,500 rpm, not at idle", parts, pressure, air) else bad("Lean at 2,500 rpm, not at idle", pressure, air, parts)
            i < -LIMIT || c < -LIMIT -> bad(
                "Rich: the ECU is removing fuel",
                Cause("Injector leaks", "Fuel pressure must hold after switching off; look for a wet plug", "Injector"),
                Cause("Purge valve stuck open", "Pinch its hose at idle: the trim returns to normal", "Purge valve"),
                Cause("Fuel pressure too high", "Fuel pressure against the spec", "Regulator, return line"),
                if (maf) Cause("MAF or front O2 sensor", "Clean the MAF; Catalyst / O2 test for the sensor", "The sensor that is off")
                else Cause("MAP or front O2 sensor", "Sensors test; Catalyst / O2 test", "The sensor that is off"),
            )
            else -> Finding(Severity.WARN, "Trims slightly outside ±10 %", "Repeat with the engine fully warm.", facts)
        }
        return out.sorted()
    }
}

/** Mode 06 misfire counts for one cylinder. */
data class MisfireCount(val cylinder: Int, val current: Int?, val average: Int?)

object MisfireAnalysis {
    /**
     * Mode 06 reply on CAN: 46, then records of 9 bytes: OBDMID, TID, unit, value (2), min (2),
     * max (2). OBDMID A2–AD are cylinders 1–12; TID 0B = average over the last 10 driving cycles,
     * 0C = current/last driving cycle.
     */
    fun parse(msg: List<Int>): List<MisfireCount> {
        if (msg.firstOrNull() != 0x46) return emptyList()
        val byCyl = LinkedHashMap<Int, Pair<Int?, Int?>>()
        msg.drop(1).chunked(9).filter { it.size == 9 }.forEach { r ->
            val mid = r[0]
            if (mid !in 0xA2..0xAD) return@forEach
            val cyl = mid - 0xA1
            val value = r[3] * 256 + r[4]
            val (cur, avg) = byCyl[cyl] ?: (null to null)
            byCyl[cyl] = when (r[1]) {
                0x0C -> value to avg
                0x0B -> cur to value
                else -> cur to avg
            }
        }
        return byCyl.map { (c, v) -> MisfireCount(c, v.first, v.second) }
    }

    /** The cylinder with the most misfires this cycle, if clearly above the others. */
    fun worst(counts: List<MisfireCount>): MisfireCount? {
        val withCounts = counts.filter { (it.current ?: 0) > 0 }
        val top = withCounts.maxByOrNull { it.current ?: 0 } ?: return null
        val second = withCounts.filter { it != top }.maxOfOrNull { it.current ?: 0 } ?: 0
        return top.takeIf { (it.current ?: 0) >= 5 && (it.current ?: 0) >= 2 * second }
    }

    /**
     * The [counts] of the cylinders this engine has. Some ECUs answer for one more. If the number of
     * [cylinders] is not known, that one shows by its zero, without the average that the others have.
     */
    fun fitted(counts: List<MisfireCount>, cylinders: Int?): List<MisfireCount> = counts.filter { c ->
        if (cylinders != null) c.cylinder <= cylinders else (c.current ?: 0) > 0 || c.average != null || counts.all { it.average == null }
    }

    /** The misfires clearly belong to one of two cylinders. */
    fun decided(from: Int, to: Int, counts: List<MisfireCount>): Boolean {
        fun at(c: Int) = counts.firstOrNull { it.cylinder == c }?.current ?: 0
        val (a, b) = at(from) to at(to)
        return maxOf(a, b) >= 5 && maxOf(a, b) > 2 * minOf(a, b)
    }

    fun evaluateBaseline(counts: List<MisfireCount>, codes: List<String>): List<Finding> {
        val out = mutableListOf<Finding>()
        val misfireCodes = codes.filter { it.startsWith("P030") }
        if (misfireCodes.isNotEmpty()) out += Finding(Severity.WARN, "Misfire codes: ${misfireCodes.joinToString()}")
        if (counts.isEmpty()) {
            out += Finding(Severity.INFO, "No Mode 06 misfire counters from this ECU", "Use the codes and the coil swap without counts.")
        } else {
            out += Finding(Severity.INFO, "Counts this cycle: " + counts.joinToString("  ") { "#${it.cylinder} ${it.current ?: "–"}" })
            val w = worst(counts)
            out += if (w != null) Finding(
                Severity.BAD, "Cylinder ${w.cylinder} misfires (${w.current} this cycle)", facts = facts(counts),
                causes = listOf(
                    Cause("Ignition coil", "Move it to another cylinder and repeat: the misfire follows", "Coil"),
                    Cause("Spark plug", "Swap it with another cylinder", "Plugs as a set"),
                ) + inside(w.cylinder),
                verify = CLEAN,
            )
            else if (counts.any { (it.current ?: 0) > 0 }) Finding(
                Severity.WARN, "Misfires spread over several cylinders", facts = facts(counts),
                causes = listOf(
                    Cause("Vacuum leak or fuel pressure", "Fuel trims test", "By its result"),
                    Cause("Spark plugs worn", "Condition and gap, all of them", "Plugs as a set"),
                    Cause("Ignition supply or ground", "12 V and ground at the coils under load", "Relay, connector, ground"),
                    Cause("Cam timing or compression", "Codes P0011 to P0017; compression of all cylinders", "By the result"),
                ),
            )
            else Finding(Severity.OK, "No misfires counted this cycle")
        }
        return out.sorted()
    }

    private const val CLEAN = "Clear the codes, repeat: no counts at idle and on the road"

    private fun facts(counts: List<MisfireCount>) = counts.map { Fact("Cylinder ${it.cylinder}", "${it.current ?: "–"}", "< 5", it.current?.let { n -> n < 5 }) }

    /** What is left when the ignition is good. */
    private fun inside(cylinder: Int) = listOf(
        Cause("Injector #$cylinder", "Swap it, or check pulse and resistance", "Injector"),
        Cause("Compression #$cylinder", "Compression within 10 % of the others; else leak-down test", "Valves, rings or head gasket, by where it leaks"),
    )

    /** After moving the coil from [from] to [to]: did the misfire follow it? */
    fun evaluateSwap(from: Int, to: Int, after: List<MisfireCount>): List<Finding> {
        val atFrom = after.firstOrNull { it.cylinder == from }?.current ?: 0
        val atTo = after.firstOrNull { it.cylinder == to }?.current ?: 0
        val out = mutableListOf(Finding(Severity.INFO, "After the swap: #$from $atFrom, #$to $atTo"))
        out += when {
            atTo >= 5 && atTo > 2 * atFrom -> Finding(Severity.BAD, "The misfire moved to #$to with the coil: replace the coil", causes = listOf(Cause("Ignition coil, now on #$to", "Confirmed by the swap", "Coil")), verify = CLEAN)
            atFrom >= 5 && atFrom > 2 * atTo -> Finding(
                Severity.BAD, "The misfire stayed on #$from: not the coil",
                causes = listOf(Cause("Spark plug #$from", "Swap it with another cylinder", "Plugs as a set")) + inside(from), verify = CLEAN,
            )
            atFrom + atTo < 5 -> Finding(Severity.WARN, "Too few misfires to tell", "Run longer or drive under load, then check again.")
            else -> Finding(Severity.WARN, "Misfires on both cylinders", causes = listOf(Cause("Coils and plugs of #$from and #$to", "Swap both with good ones", "What the misfire follows")))
        }
        return out.sorted()
    }
}
