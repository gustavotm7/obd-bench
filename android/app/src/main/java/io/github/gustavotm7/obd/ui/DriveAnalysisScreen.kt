package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.LogAnalysisController.Drive
import io.github.gustavotm7.obd.control.LogAnalysisController.Log
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.wheels.DriveComparison
import io.github.gustavotm7.obd.wheels.RL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a log was picked with: a CSV that comes from a mail or a cloud drive often has another type. */
val LOG_TYPES = arrayOf("text/*", "application/octet-stream", "*/*")

/** The drives in a log, one at a time, or two of them side by side: before and after a repair. */
@Composable
fun DriveAnalysisScreen(vm: MainViewModel) {
    val a = vm.logAnalysis
    val st by a.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) a.analyse(uri) }
    BackHandler(onBack = a::back)
    val log = st.log
    Column(Modifier.fillMaxSize()) {
        val deeper = log != null && (st.busy || st.choosing || st.other != null)
        BackRow(if (deeper) "‹ Back" else "‹ Logs", if (st.choosing) "Compare with" else if (st.comparison != null) "Before and after" else "Recorded drive", onBack = a::back)
        Column(
            Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            st.problem?.let { Text(it, color = Palette.bad) }
            val both = st.comparison
            when {
                st.busy -> { Text("Analysing…", color = Palette.muted); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                log == null -> {}
                st.choosing -> Choice(vm, log, st.files)
                both != null -> Compared(vm, both, st.inOrder)
                else -> {
                    DriveChips(log) { a.show(log, it) }
                    DriveReportCards(log.drive.report, log.name, log.drive.setup) { NotedSetup(vm, log.drive) }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        if (st.busy || log == null) return@Column
        ActionBar {
            when {
                st.choosing -> BarButton("A file from elsewhere…", { pick.launch(LOG_TYPES) })
                else -> {
                    BarButton(if (st.other == null) "Compare" else "Another drive", { a.choose(true) }, main = st.other == null)
                    BarButton("Share", {
                        val c = st.comparison
                        val d = log.drive
                        if (c != null) shareText(context, "Before and after", c.toText())
                        else shareDrive(context, d.report, d.file, if (d.setup.isEmpty) emptyList() else d.setup.rows(d.startMs, d.startMs))
                    }, main = st.other != null)
                }
            }
        }
    }
}

/** "12:35 · 3.5 km", with the day where it is not clear. */
private fun Drive.label(day: Boolean): String {
    // Plain monitor text has no times of its own.
    val time = if (startMs < 1_000_000_000_000) "Drive" else SimpleDateFormat(if (day) "d MMM HH:mm" else "HH:mm", Locale.US).format(Date(startMs))
    return "$time · ${shown(report.distanceKm, "km", 1)}"
}

private fun Log.severalDays() = drives.map { SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(it.startMs)) }.distinct().size > 1

/** One app session may hold several drives. Nothing to see if it is only one. */
@Composable
private fun DriveChips(log: Log, onPick: (Int) -> Unit) {
    if (log.drives.size < 2) return
    val day = log.severalDays()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        log.drives.forEachIndexed { i, d -> FilterChip(i == log.at, { onPick(i) }, { Text(d.label(day)) }, Modifier.heightIn(min = 48.dp)) }
    }
}

@Composable
private fun NotedSetup(vm: MainViewModel, d: Drive) = key(d.log, d.startMs) { // fields that are open belong to this drive only
    if (d.file != null) SetupRow(d.setup, if (vm.logAnalysis.isLatest(d)) "Goes into this drive and the next ones." else "What was fitted on this drive. It is added to its log.") { vm.logAnalysis.noteSetup(d, it) }
    else if (!d.setup.isEmpty) Text(d.setup.text(), Modifier.padding(vertical = 4.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
}

/** What to compare with: the other drives of this log, then the other logs that have one. */
@Composable
private fun Choice(vm: MainViewModel, log: Log, files: List<java.io.File>?) {
    val rest = log.drives.indices.filter { it != log.at }
    if (rest.isNotEmpty()) SectionCard {
        Label("In the same log")
        rest.forEachIndexed { n, i -> PickRow(log.drives[i].label(true), n > 0) { vm.logAnalysis.compareWith(i) } }
    }
    when {
        files == null -> Text("Looking for logs with a drive…", color = Palette.muted)
        files.isNotEmpty() -> SectionCard {
            Label("Other logs with a drive")
            files.forEachIndexed { n, f -> PickRow(f.nameWithoutExtension, n > 0) { vm.logAnalysis.analyse(f) } }
        }
        rest.isEmpty() -> Text("No other log with a drive on this phone.", color = Palette.muted)
    }
}

@Composable
private fun PickRow(text: String, line: Boolean, onClick: () -> Unit) {
    if (line) HorizontalDivider(color = Palette.line)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { Text(text) }
}

@Composable
private fun Compared(vm: MainViewModel, c: DriveComparison, logs: List<Log>) {
    Text(
        c.verdict, style = MaterialTheme.typography.titleMedium,
        color = when (c.outcome) { DriveComparison.Outcome.STILL_THERE -> Palette.bad; DriveComparison.Outcome.NOT_PROVEN -> Palette.warn; else -> Palette.ok },
    )
    val rings = listOf("RL after" to c.after, "RL before" to c.before).mapNotNull { (n, r) -> r.ring(RL)?.let { Triple(n, if (r === c.after) WHEEL_COLORS[RL] else Palette.muted, it) } }
    if (rings.isNotEmpty()) SectionCard { RingLines(rings) }
    SectionCard {
        CompareRow("", "Before", "After", bold = true)
        c.rows.forEach { CompareRow(it.what, it.before, it.after) }
    }
    // Which drives these are, and what was fitted: the note is often still missing.
    logs.forEachIndexed { n, log ->
        SectionCard {
            Label((if (n == 0) "Before: " else "After: ") + log.drive.label(true))
            DriveChips(log) { vm.logAnalysis.show(log, it) }
            NotedSetup(vm, log.drive)
        }
    }
}

@Composable
private fun CompareRow(what: String, before: String, after: String, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val style = MaterialTheme.typography.bodySmall
        Text(what, Modifier.weight(1f), color = Palette.muted, style = style)
        for (v in listOf(before, after)) Text(v, Modifier.weight(1f), style = style, fontWeight = if (bold) FontWeight.SemiBold else null)
    }
}
