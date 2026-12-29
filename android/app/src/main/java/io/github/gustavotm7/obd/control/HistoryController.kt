package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.history.CarHistory
import io.github.gustavotm7.obd.history.Measure
import io.github.gustavotm7.obd.history.Repair
import io.github.gustavotm7.obd.history.Run
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.DriveReport
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.RingProfile
import io.github.gustavotm7.obd.workflows.Severity
import io.github.gustavotm7.obd.workflows.WorkflowState
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Keeps what the tests measured, per car, and what was repaired. Only on this phone. */
class HistoryController(private val g: AppGraph, private val diag: DiagnosticsController, private val replaying: () -> Boolean) {
    /** [car]: whose history this is; null while the car is not known. */
    data class State(val car: String? = null, val history: CarHistory = CarHistory())

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val connected get() = g.session.state.value is SessionState.Ready
    private val simulated get() = (g.session.state.value as? SessionState.Ready)?.info?.simulated == true

    private fun vin(): String? = diag.scan.value.vin ?: diag.engine.value.vin

    /** The car and the connection with which the recording of the wheels began. */
    private var driving: Pair<String?, Long>? = null

    /** By the VIN; a car that does not tell it by the one on its plate, or by its own profile. "Any car" could be any. */
    private fun known(): String? = vin() ?: diag.plateVin.value ?: g.profile.takeIf { it !== Vehicles.AnyCar }?.id

    /** The connected car, or else the last one that has a history. */
    fun load() = show(if (connected) known() else g.prefs.getString(LAST, null))

    @Synchronized
    private fun show(car: String?) {
        if (car != null && car == _state.value.car) return
        _state.value = State(car, CarHistory.decode(car?.let { g.prefs.getString(KEY + it, null) }))
    }

    @Synchronized
    private fun change(f: (CarHistory) -> CarHistory) {
        val s = _state.value
        val car = s.car ?: return
        val h = f(s.history)
        _state.value = State(car, h)
        g.prefs.edit().apply {
            if (h.isEmpty) remove(KEY + car) else putString(KEY + car, h.encode())
            if (!simulated) putString(LAST, car)
        }.apply()
    }

    /** A guided test has ended. Null if it measured nothing to keep, or the car is not known. */
    suspend fun ended(test: WorkflowId, st: WorkflowState, fromMs: Long): Run? {
        val first = st.findings?.firstOrNull() ?: return null
        // These two have no numbers to compare, but what they said on that day is worth knowing.
        if (st.values.isEmpty() && test != WorkflowId.MISFIRE && test != WorkflowId.READINESS) return null
        return add(vin(), Run(fromMs, test, first.severity, first.title, st.values))
    }

    fun recordingBegins() { driving = if (replaying()) null else vin() to g.session.connectionId }

    /**
     * A recording of the wheels has ended, whichever page started it. It may end because another car is connected:
     * then it still belongs to the one it began with.
     */
    suspend fun ended(r: DriveReport): Run? {
        val ring = r.ring(RL)?.takeIf { it.shape != RingProfile.Shape.UNKNOWN }
        if (ring == null && !r.worthKeeping) return null
        val values = listOfNotNull(ring?.let { Measure.RING_RL to abs(it.step) }, r.rlRrStraight?.let { Measure.LEFT_RIGHT to it }).toMap()
        val severity = when { r.faults.isNotEmpty() || r.ringResult() != null -> Severity.BAD; r.tooShort() != null -> Severity.INFO; else -> Severity.OK }
        val (car, connection) = driving ?: return null
        if (car == null && connection != g.session.connectionId) return null
        return add(car, Run(r.startWallMs, WorkflowId.WHEEL_SENSOR, severity, r.verdict().split(". ").take(if (r.ringResult() != null && r.faults.isEmpty()) 2 else 1).joinToString(". "), values))
    }

    private suspend fun add(vin: String?, r: Run): Run? {
        for ((m, v) in r.values) g.logger.log(Source.REPORT, id = r.test.name, name = "measured", rawHex = m.name, value = v.toString(), unit = m.unit)
        // The first scan reads the VIN; without one it is asked for here.
        val car = vin ?: runCatching { g.obd.cachedVin() }.getOrNull() ?: known()
        show(car)
        if (car == null) return null
        add(r)
        return r
    }

    /** [atMs]: on the result page the repair was done before the test that has just ended. */
    fun repaired(text: String, atMs: Long = System.currentTimeMillis()) {
        if (text.isBlank()) return
        g.logger.log(Source.SYS, name = "repair", value = text.trim())
        change { it.with(Repair(atMs, text.trim())) }
    }

    /** Into the history that is shown. */
    fun add(r: Run) = change { it.with(r) }
    fun remove(r: Run) = change { it.without(r) }
    fun remove(r: Repair) = change { it.without(r) }

    /** Whether it was the repair that helped: only this proves a diagnosis. */
    fun outcome(r: Repair, fixed: Boolean) {
        g.logger.log(Source.SYS, name = "repair_outcome", rawHex = r.text, value = if (fixed) "fixed" else "not fixed")
        change { it.outcome(r, fixed) }
    }

    private companion object {
        const val KEY = "history_"
        const val LAST = "last_history"
    }
}
