package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.FreezeFrame
import io.github.gustavotm7.obd.util.differenceShown
import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlin.math.abs

/**
 * What to do about an engine code: under which conditions it was set, the values from then against their limits, and
 * the probable causes with test and repair. The app's own tests come first where they can tell the causes apart.
 */
object CodeGuide {
    private const val TRIM_LIMIT = 10.0

    /** [frame]: the freeze frame of this very code. [noCatalyst]: the owner says that there is none. Null: nothing to say. */
    fun of(code: String, frame: FreezeFrame?, noCatalyst: Boolean = false): Finding? {
        val v = frame?.values.orEmpty().associate { it.pid to it.value }
        val trim = v[0x06]?.let { s -> v[0x07]?.let { s + it } }
        val facts = listOfNotNull(
            trim?.let { Fact("Fuel trim, total", "%+.1f %%".format(Locale.US, it), "±10 %", abs(it) <= TRIM_LIMIT) },
            v[0x42]?.takeIf { (v[0x0C] ?: 0.0) > RUNNING_RPM }?.let { Fact("Voltage, engine running", "${f2(it)} V", "13–15 V", it in 13.0..15.0) },
        )
        val own = causes(code, noCatalyst)
        // The mixture counts for these, but it is not what the code itself is about.
        val mixture = if (trim == null || abs(trim) <= TRIM_LIMIT || !takesMixture(code)) emptyList() else listOf(
            if (trim > 0) Cause("Mixture was lean", "Fuel trims test; exhaust leak ahead of the front O2 sensor, vacuum leak", "By the result, before anything else")
            else Cause("Mixture was rich", "Fuel trims test; leaking injector, purge valve", "By the result, before anything else"),
        )
        if (facts.isEmpty() && own.isEmpty()) return null
        val expected = noCatalyst && isCatalyst(code)
        return Finding(
            if (expected) Severity.INFO else Severity.WARN, if (expected) "Expected: no catalyst fitted" else "", setAt(v).orEmpty(), facts, mixture + own,
            if (own.isEmpty() || expected) "" else "Clear, drive under the same conditions, read again",
        )
    }

    fun isCatalyst(code: String) = code in setOf("P0420", "P0421", "P0430", "P0431")

    private fun takesMixture(code: String) = isCatalyst(code) || code.startsWith("P030") || code == "P050B" || code == "P050D" || code == "P050E"

    /** "Set while cruising: 109 km/h, 2622 rpm, coolant 90 °C". */
    private fun setAt(v: Map<Int, Double>): String? {
        val rpm = v[0x0C] ?: return null
        val speed = v[0x0D]
        val load = v[0x04]
        val how = when {
            rpm <= RUNNING_RPM -> "with the engine off"
            (v[0x05] ?: 99.0) < 50 -> "with a cold engine"
            speed != null && speed < 3 -> if (rpm < 1300) "at idle" else "standing"
            load != null && load >= 70 -> "under load"
            else -> "while driving"
        }
        return "Set $how: " + listOfNotNull(speed?.let { shown(it, "km/h") }, "${f0(rpm)} rpm", v[0x05]?.let { "coolant " + shown(it, "°C") }).joinToString(", ")
    }

    private fun causes(code: String, noCatalyst: Boolean): List<Cause> = when {
        isCatalyst(code) -> if (noCatalyst) emptyList() else listOf(
            Cause("Exhaust leak up to the rear O2 sensor", "Smoke test or cold start: joints, flex pipe, sensor threads", "Gasket or pipe"),
            Cause("Rear O2 sensor", "Catalyst / O2 test", "Sensor"),
            Cause("Catalyst worn", "Catalyst / O2 test, once the two above are fine", "Catalytic converter"),
        )
        code == "P0171" || code == "P0174" -> listOf(
            Cause("Vacuum leak", "Fuel trims test: high at idle, normal at 2,500 rpm", "Smoke test, then hose or gasket"),
            Cause("Fuel pressure or MAF", "Fuel trims test: high at both, or only at 2,500 rpm", "Fuel pressure first, then clean the MAF"),
        )
        code == "P0172" || code == "P0175" -> listOf(
            Cause("Injector leaks", "Fuel pressure must hold after switching off", "Injector"),
            Cause("Purge valve stuck open", "Pinch its hose at idle: the trim returns to normal", "Purge valve"),
            Cause("Fuel pressure too high", "Fuel pressure against the spec", "Regulator"),
        )
        code == "P0300" -> listOf(
            Cause("Mixture or fuel pressure", "Fuel trims test", "By its result"),
            Cause("Spark plugs", "Condition and gap, all of them", "Plugs as a set"),
        )
        code.matches(Regex("P03(0[1-9]|1[0-2])")) -> code.takeLast(2).trimStart('0').let { n ->
            listOf(
                Cause("Ignition coil #$n", "Misfire test: swap the coil, the misfire follows", "Coil"),
                Cause("Spark plug #$n", "Swap it with another cylinder", "Plugs as a set"),
                Cause("Injector or compression #$n", "Swap the injector; compression within 10 %", "By the result"),
            )
        }
        code == "P0128" -> listOf(
            Cause("Thermostat stuck open", "Warm-up test from cold", "Thermostat"),
            Cause("Coolant low", "Level cold", "Fill and bleed"),
        )
        code == "P0299" -> listOf(
            Cause("Boost leak", "Pressure test the charge pipes", "Coupler, clamp, intercooler"),
            Cause("Wastegate or its control", "Turbo pull test; actuator holds vacuum or pressure", "Actuator, solenoid, hose"),
            Cause("Turbo", "Shaft play, wheels; exhaust leak ahead of it", "Turbo"),
        )
        code in setOf("P0135", "P0141", "P0155", "P0161") -> listOf(
            Cause("Heater fuse or supply", "Fuse, 12 V at the plug with the ignition on", "Fuse, wire"),
            Cause("Sensor heater", "Resistance at the plug: a few ohms", "O2 sensor"),
        )
        code in setOf("P0442", "P0455", "P0456") -> listOf(
            Cause("Fuel cap", "Seal clean and whole, closed until it clicks", "Cap"),
            Cause("Hose or purge valve", "Smoke test of the tank ventilation", "Hose, valve"),
        )
        code == "P050B" || code == "P050A" || code == "P050D" -> listOf(
            Cause("Vacuum leak or unmetered air", "Fuel trims test, smoke test", "Hose or gasket"),
            Cause("Throttle body dirty", "Look at the plate; idle when cold", "Clean, relearn"),
            Cause("Coolant temperature sensor", "Sensors test after a night: within ${differenceShown(5.0, "°C")} of the intake air", "Sensor"),
            Cause("Engine software", "Ask the dealer for an update; a tune can set it too", "Update"),
        )
        else -> emptyList()
    }
}
