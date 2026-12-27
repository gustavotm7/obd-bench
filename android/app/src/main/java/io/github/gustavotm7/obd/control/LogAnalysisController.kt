package io.github.gustavotm7.obd.control

import android.net.Uri
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.RecordedLog
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.wheels.DriveComparison
import io.github.gustavotm7.obd.wheels.DriveReport
import io.github.gustavotm7.obd.wheels.LogAnalysis
import io.github.gustavotm7.obd.wheels.Setup
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Runs recorded drives through the same wheel-speed fault detection as the live monitor, and compares two of them. */
class LogAnalysisController(private val g: AppGraph, private val connection: ConnectionController) {
    /** One drive, judged. [file]: the log on this phone, so that the setup can be noted later. */
    data class Drive(val log: String, val file: File?, val startMs: Long, val endMs: Long, val report: DriveReport, val setup: Setup)

    /** The drives in a log, and which of them is looked at: [drive]. */
    data class Log(val name: String, val file: File?, val drives: List<Drive>, val at: Int) {
        val drive get() = drives[at]
    }

    /**
     * [log]: the one that is looked at. [other]: compared with it, a drive of another log or of the same.
     * [choosing]: the user picks what to compare with, also one of [files].
     */
    data class State(
        val busy: Boolean = false, val log: Log? = null, val other: Log? = null, val choosing: Boolean = false,
        val files: List<File>? = null, val problem: String? = null,
    ) {
        val open: Boolean get() = busy || log != null || problem != null
        val comparison: DriveComparison? by lazy { other?.drive?.let { b -> log!!.drive.let { a -> DriveComparison(a.report, b.report, a.setup, b.setup) } } }

        /** The older of the two, then the newer. */
        val inOrder: List<Log> get() = listOfNotNull(log, other).sortedBy { it.drive.report.startWallMs }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null
    private var looking: Job? = null

    /** Only cars with a wheel-counter mapping have something to analyse. */
    val supported: Boolean get() = g.profile.wheels != null

    fun analyse(uri: Uri) = analyse(null) { connection.readLog(uri) }
    fun analyse(f: File) = analyse(f) { connection.readLog(f) }

    private fun analyse(file: File?, read: () -> RecordedLog) {
        val cfg = g.profile.wheels ?: return
        val before = _state.value
        if (before.busy) return
        val first = before.log.takeIf { before.choosing }
        _state.value = State(busy = true, log = first)
        job = g.scope.launch {
            val next = try {
                val r = read()
                val drives = r.drives.map { d -> ensureActive(); Drive(r.name, file, d.startMs, d.endMs, LogAnalysis.analyse(d, cfg, g.circumferenceM).report, d.setup) }
                // The longest one says the most.
                if (drives.isEmpty()) null to "No ${cfg.canId} frames found in ${r.name}" else Log(r.name, file, drives, drives.indices.maxBy { drives[it].report.distanceKm }) to null
            } catch (e: Exception) {
                ensureActive()
                null to e.text
            }
            ensureActive()
            val (log, problem) = next
            log?.drives?.forEach { g.logger.log(Source.REPORT, name = "analysed_log", rawHex = it.log, value = it.report.verdict()) }
            _state.value = if (first != null) State(log = first, other = log, choosing = log == null, files = before.files, problem = problem) else State(log = log, problem = problem)
        }
    }

    /** Looks at another drive of the same log. */
    fun show(log: Log, at: Int) = _state.update { s -> if (s.log === log) s.copy(log = log.copy(at = at)) else if (s.other === log) s.copy(other = log.copy(at = at)) else s }

    /** Before and after a repair: which drive shall stand beside this one? */
    fun choose(on: Boolean) {
        _state.update { it.copy(choosing = on && it.log != null, other = null, problem = null) }
        looking?.cancel()
        if (!_state.value.choosing) return
        val id = g.profile.wheels?.canId ?: return
        looking = g.scope.launch(Dispatchers.IO) {
            g.logger.flush()
            val not = _state.value.log?.file
            val files = g.logDir.listFiles { f -> f.name.startsWith("OBD_") && f.name.endsWith(".csv") && f != not }.orEmpty().sortedByDescending { it.name }
                .filter { f -> ensureActive(); runCatching { LogReader.hasFrames(f, id) }.getOrDefault(false) }
            _state.update { if (it.choosing) it.copy(files = files) else it }
        }
    }

    /** With another drive of the same log. */
    fun compareWith(at: Int) = _state.update { s -> s.copy(other = s.log?.copy(at = at), choosing = false, problem = null) }

    /** One step back: from the choice or the comparison to the drive, from there to the logs. */
    fun back() {
        val s = _state.value
        if (s.busy) job?.cancel()
        looking?.cancel()
        _state.value = if (s.log != null && (s.busy || s.choosing || s.other != null)) State(log = s.log) else State()
    }

    /** The drive that is recorded now, or the last one of this session: what is noted for it holds for the next ones too. */
    fun isLatest(d: Drive): Boolean = d.file == g.logger.file && listOfNotNull(_state.value.log, _state.value.other).any { it.drives.last().startMs == d.startMs && it.file == d.file }

    /** Notes what was fitted on a drive, also a while after it. */
    fun noteSetup(d: Drive, setup: Setup) {
        val f = d.file ?: return
        if (isLatest(d)) g.saveSetup(setup)
        val rows = setup.rows(System.currentTimeMillis(), d.startMs)
        if (f == g.logger.file) g.logger.add(rows) else g.scope.launch(Dispatchers.IO) { f.appendText(rows.joinToString("") { it + "\n" }) }
        fun Log?.noted() = this?.copy(drives = drives.map { if (it.file == f && it.startMs == d.startMs) it.copy(setup = setup) else it })
        _state.update { it.copy(log = it.log.noted(), other = it.other.noted()) }
    }
}
