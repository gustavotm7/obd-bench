package io.github.gustavotm7.obd.history

import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.valueShown

/** Which way a number is better. */
enum class Good {
    HIGH, LOW,
    /** The nearer to [Measure.target], the better. */
    NEAR,
    /** It only says that something is different. */
    NEITHER,
}

/**
 * A number that a guided test measures in the same way each time, so that two of them can be compared. Its name is
 * what is stored: it must not change.
 *
 * [noise]: how far two readings of a car on which nothing has changed may lie apart, by the adapter, the weather and
 * the driver. Less is "the same". These are estimates. From four runs on, what lies between the car's own lowest and highest is the same too.
 *
 * Not in here is what depends on how long the engine ran or on when the codes were cleared, like misfire counts.
 */
enum class Measure(val label: String, val unit: String, val digits: Int, val noise: Double, val good: Good, val target: Double = 0.0) {
    BATTERY_REST("Battery at rest", "V", 2, 0.15, Good.HIGH),
    BATTERY_CRANK("Cranking, lowest", "V", 2, 0.4, Good.HIGH),
    /** Too high is as bad as too low, and a smart alternator changes it by itself. */
    CHARGE_IDLE("Charging at idle", "V", 2, 0.25, Good.NEITHER),
    CHARGE_LOADS("Charging with loads", "V", 2, 0.25, Good.HIGH),
    TRIM_IDLE("Fuel trim at idle", "%", 1, 3.0, Good.NEAR),
    TRIM_2500("Fuel trim at 2,500 rpm", "%", 1, 3.0, Good.NEAR),
    CAT_SHARE("Rear O2 signal against front", "%", 0, 12.0, Good.LOW),
    CAT_SHARE_2("Rear O2 against front, bank 2", "%", 0, 12.0, Good.LOW),
    CAT_CHANGES("Rear O2 changes in 10 s", "", 1, 2.0, Good.LOW),
    CAT_CHANGES_2("Rear O2 changes in 10 s, bank 2", "", 1, 2.0, Good.LOW),
    MAP_BARO("Manifold minus barometric", "kPa", 1, 1.5, Good.NEAR),
    THROTTLE_REST("Throttle, pedal released", "%", 1, 1.5, Good.NEITHER),
    /** By the weather and the way too, so it is never called better or worse. */
    WARM_MINUTES("Cold start to 80 °C", "min", 1, 4.0, Good.NEITHER),
    BOOST("Peak boost", "bar", 2, 0.08, Good.HIGH),
    BOOST_RPM("90 % of peak boost by", "rpm", 0, 300.0, Good.LOW),
    LAMBDA_BOOST("Leanest under boost", "λ", 2, 0.03, Good.LOW),
    POWER("Power, estimate", "CV", 0, 12.0, Good.HIGH),
    RING_RL("Rear left ring, step per turn", "pulses", 2, 0.25, Good.LOW),
    LEFT_RIGHT("Rear left / right on straights", "", 4, 0.004, Good.NEAR, 1.0),
    ;

    fun text(v: Double): String = (if (good == Good.NEAR && target == 0.0 && valueShown(v, unit) > 0) "+" else "") + shown(v, unit, digits)

    /** The label in the user's units. */
    val title: String get() = if (this == WARM_MINUTES) label.replace("80 °C", shown(80.0, "°C")) else label

    companion object {
        fun of(name: String): Measure? = entries.firstOrNull { it.name == name }
    }
}
