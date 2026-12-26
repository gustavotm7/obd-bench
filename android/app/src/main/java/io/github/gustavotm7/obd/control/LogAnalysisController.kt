package io.github.gustavotm7.obd.control

import android.net.Uri
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.RecordedDrive
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.wheels.DriveComparison
import io.github.gustavotm7.obd.wheels.LogAnalysis
import io.github.gustavotm7.obd.wheels.LogAnalysisResult
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Runs a recorded drive through the same wheel-speed fault detection as the live monitor. */
class LogAnalysisController(private val g: AppGraph, private val connection: ConnectionController) {
    data class Analysis(val name: String, val frames: Int = 0, val result: LogAnalysisResult? = null, val error: String? = null)

    /** [earlier]: the log that [last] is compared with. [comparing]: the next one analysed is compared with [last]. */
    data class State(val busy: Boolean = false, val last: Analysis? = null, val comparing: Boolean = false, val earlier: Analysis? = null, val problem: String? = null) {
        val comparison: DriveComparison? get() = earlier?.result?.let { a -> last?.result?.let { b -> DriveComparison(a.report, b.report) } }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Only cars with a wheel-counter mapping have something to analyse. */
    val supported: Boolean get() = g.profile.wheels != null

    fun analyse(uri: Uri) = analyse { connection.readLog(uri) }
    fun analyse(f: File) = analyse { connection.readLog(f) }

    /** The next log that is analysed stands beside the last one: before and after a repair. */
    fun compare(on: Boolean) = _state.update { it.copy(comparing = on && it.last?.result != null) }

    private fun analyse(read: () -> RecordedDrive) {
        val cfg = g.profile.wheels ?: return
        val st = _state.value
        if (st.busy) return
        val first = st.last.takeIf { st.comparing }
        _state.value = State(busy = true, last = first)
        g.scope.launch {
            val a = try {
                val (name, frames, clears) = read()
                if (frames.isEmpty()) Analysis(name, error = "No ${cfg.canId} frames found")
                else Analysis(name, frames.size, LogAnalysis.analyse(frames, cfg, g.circumferenceM, clears))
            } catch (e: Exception) {
                Analysis("", error = e.text)
            }
            a.result?.let { g.logger.log(Source.REPORT, name = "analysed_log", rawHex = a.name, value = it.report.verdict()) }
            // One that cannot be read does not end the comparison.
            _state.value = if (first != null && a.result == null) State(last = first, comparing = true, problem = "${a.name}: ${a.error}") else State(last = a, earlier = first)
        }
    }
}
