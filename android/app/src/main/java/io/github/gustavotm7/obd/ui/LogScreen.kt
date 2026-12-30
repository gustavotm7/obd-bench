package io.github.gustavotm7.obd.ui

import androidx.compose.runtime.key
import androidx.compose.foundation.lazy.rememberLazyListState
import io.github.gustavotm7.obd.support.ImprovementPackage
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.Date
import java.text.SimpleDateFormat
import io.github.gustavotm7.obd.util.plural
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun LogScreen(vm: MainViewModel) {
    var viewing by remember { mutableStateOf<File?>(null) }
    var open by remember { mutableStateOf<File?>(null) }
    BackHandler(enabled = viewing != null) { viewing = null }
    viewing?.let { f ->
        LogViewer(f, onBack = { viewing = null })
        return
    }
    val analysis by vm.logAnalysis.state.collectAsStateWithLifecycle()
    if (analysis.open) return DriveAnalysisScreen(vm)
    LogList(vm, open, { open = it }, onView = { vm.logger.flush(); viewing = it })
}

/** Every session on the phone, newest first, by day; and the page of the one that is [open]. */
@Composable
private fun LogList(vm: MainViewModel, open: File?, onOpen: (File?) -> Unit, onView: (File) -> Unit) {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.logAnalysis.analyse(uri) }
    val list = rememberLazyListState()
    var current by remember { mutableStateOf(vm.logger.file) }
    var older by remember { mutableStateOf<List<File>>(emptyList()) }

    // What helps to improve the app, in one file.
    var fresh by remember { mutableStateOf<MainViewModel.ForImprovement?>(null) }
    var packing by remember { mutableStateOf(false) }
    var said by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberSaver("application/zip")
    val scope = rememberCoroutineScope()
    LaunchedEffect(packing, said) { if (!packing) fresh = vm.forImprovement() }
    fun pack(then: suspend (ImprovementPackage.Written) -> Unit) {
        packing = true
        said = null
        scope.launch {
            val p = runCatching { vm.improvementPackage() }.getOrNull()
            if (p != null) then(p) else said = "The file could not be made"
            packing = false
        }
    }

    // One log is deleted at once, and can be taken back for a few seconds. All of them is worth a question.
    var removed by remember { mutableStateOf<File?>(null) }
    var deletingAll by remember { mutableStateOf(false) }
    fun bin(f: File) = File(f.path + ".deleted")
    fun remove(f: File) {
        removed?.let { bin(it).delete() }
        if (f.renameTo(bin(f))) {
            older = older - f
            removed = f
        }
    }
    LaunchedEffect(removed) {
        val f = removed ?: return@LaunchedEffect
        delay(UNDO_MS)
        bin(f).delete()
        removed = null
    }
    DisposableEffect(Unit) { onDispose { vm.logDir.listFiles { f -> f.name.endsWith(".deleted") }?.forEach { it.delete() } } }
    if (deletingAll) {
        AlertDialog(
            onDismissRequest = { deletingAll = false },
            containerColor = Palette.card,
            title = { Text("Delete ${older.size} logs?") },
            text = { Text("Every earlier session and capture on this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    older.forEach { it.delete() }
                    older = emptyList()
                    deletingAll = false
                }) { Text("Delete all", color = Palette.bad) }
            },
            dismissButton = { TextButton(onClick = { deletingAll = false }) { Text("Keep") } },
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            current = vm.logger.file // changes when it becomes known which car this is
            older = withContext(Dispatchers.IO) {
                vm.logDir.listFiles { f -> f.name.endsWith(".csv") && f != current }
                    ?.sortedByDescending(::logStart).orEmpty()
            }
            delay(1500)
        }
    }

    if (open != null) {
        BackHandler { onOpen(null) }
        // The running session gets another file as soon as it is known which car this is.
        val live = open == current || !open.exists()
        return SessionPage(vm, if (live) current else open, live, onBack = { onOpen(null) }, onRows = { onView(if (live) current else open) }, onDelete = { onOpen(null); remove(open) })
    }
    Column(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.weight(1f).imePadding().padding(horizontal = 16.dp), list,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        item {
            SectionCard {
                SessionRow(vm, current, live = true, label = "This session") { onOpen(current) }
            }
        }
        item {
            val f = fresh
            SectionCard {
                Label("For improvement")
                Text(
                    when {
                        f == null -> "…"
                        f.all == 0 -> "No log from a car yet"
                        f.new > 0 -> plural(f.new, "new log")
                        else -> "Nothing new" + (f.lastMs?.let { " since ${SimpleDateFormat("d MMM", Locale.US).format(Date(it))}" } ?: "") + ": " + (if (f.all == 1) "sends the log again" else "sends all ${f.all} again")
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text("One file with logs, car history, your ratings and crashes. Without VIN, Bluetooth address and positions.", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                val ready = f != null && f.all > 0 && !packing
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigOutlinedButton("Send", {
                        pack { p -> shareFiles(context, listOf(p.file), "application/zip") { vm.improvementSent(p); said = "Handed over: ${p.file.name}" } }
                    }, Modifier.weight(1f), enabled = ready)
                    BigOutlinedButton("Download", {
                        pack { p -> save(p.file) { where -> if (where != null) vm.improvementSent(p); said = where ?: "It could not be saved" } }
                    }, Modifier.weight(1f), enabled = ready)
                }
                said?.let { Text(it, Modifier.padding(top = 6.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
            }
        }
        older.groupBy { day.format(logStart(it)) }.forEach { (name, files) ->
            item(key = name) {
                SectionCard {
                    Label(name)
                    files.forEachIndexed { i, f ->
                        if (i > 0) HorizontalDivider(color = Palette.line)
                        key(f) { SessionRow(vm, f, live = false) { onOpen(f) } }
                    }
                }
            }
        }
        if (vm.logAnalysis.supported) item { BigOutlinedButton("Analyse a file from elsewhere…", { pick.launch(LOG_TYPES) }) }
        if (older.isNotEmpty()) item { TextButton(onClick = { deletingAll = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete all earlier", color = Palette.bad) } }
        item { Spacer(Modifier.height(12.dp)) }
    }
    removed?.let { f ->
        ActionBar {
            Text("Deleted ${f.name}", Modifier.weight(1f).align(Alignment.CenterVertically), color = Palette.muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            TextButton(onClick = { bin(f).renameTo(f); older = (older + f).sortedByDescending(::logStart); removed = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Undo") }
        }
    }
    }
}

private val day = SimpleDateFormat("EEE d MMM yyyy", Locale.US)
private const val UNDO_MS = 6000L
