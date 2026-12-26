package io.github.gustavotm7.obd.wheels

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tyre circumference from the car's own speed (PID 0D) against the turns of the front wheels. The car tells
 * whole km/h only, and may itself be off, so one speed gives a first idea and no more: it needs several.
 */
class ObdCalibration {
    /** [speeds]: different speeds, 10 km/h apart. [spreadM]: how far they are from each other. */
    data class Estimate(val circumferenceM: Double, val speeds: Int, val samples: Int, val spreadM: Double) {
        val provisional: Boolean get() = speeds < 3 || spreadM > 0.015 * circumferenceM
    }

    private class Sample(val kmh: Double, val circumferenceM: Double)

    private val samples = ArrayList<Sample>()

    /**
     * [obdKmh] was read while the front wheels turned at [before] and [after] km/h, reckoned with
     * [circumferenceM]. Counts only at a steady speed. True if it did.
     */
    fun add(obdKmh: Double, before: Double, after: Double, circumferenceM: Double): Boolean {
        val front = (before + after) / 2
        if (obdKmh < 30 || front < 20 || abs(before - after) > 0.01 * front) return false
        val c = obdKmh / front * circumferenceM
        if (c !in 1.5..2.6) return false
        samples += Sample(obdKmh, c)
        return true
    }

    fun clear() = samples.clear()

    fun estimate(): Estimate? {
        if (samples.isEmpty()) return null
        val each = samples.groupBy { (it.kmh / 10).roundToInt() }.values.map { g -> g.map { it.circumferenceM }.average() }
        return Estimate(each.average(), each.size, samples.size, each.max() - each.min())
    }
}
