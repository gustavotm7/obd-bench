package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.log.LogBook
import io.github.gustavotm7.obd.workflows.Severity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** When a log begins, from its name: OBD_<car>_<date>_<time>. */
fun logStart(f: File): Date = Regex("\\d{8}_\\d{6}").findAll(f.name).lastOrNull()?.let { runCatching { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(it.value) }.getOrNull() } ?: Date(f.lastModified())

fun isCapture(f: File) = f.name.startsWith("CAPTURE_")

/** What was read from a log: [done] is false until it was read once. */
class SessionRead(val session: LogBook.Session?, val done: Boolean)

/** The events of a log. The log of the running session ([live]) is read again while it grows, but never so often that it costs much. */
@Composable
fun sessionOf(vm: MainViewModel, f: File, live: Boolean): State<SessionRead> = produceState(SessionRead(null, isCapture(f)), f, live) {
    if (isCapture(f)) return@produceState
    do {
        val t0 = System.currentTimeMillis()
        value = SessionRead(withContext(Dispatchers.IO) { if (live) vm.logger.flush(); LogBook.of(f) }, true)
        if (live) delay(maxOf(5_000, (System.currentTimeMillis() - t0) * 20))
    } while (live)
}

private fun Severity?.color() = when (this) {
    Severity.BAD -> Palette.bad
    Severity.WARN -> Palette.warn
    Severity.OK -> Palette.ok
    else -> Palette.muted
}

private fun length(s: LogBook.Session): String = ((s.endMs - s.startMs) / 60_000).let { if (it < 1) "under 1 min" else if (it < 120) "$it min" else "${it / 60} h ${it % 60} min" }

@Composable
private fun Dot(s: Severity?) = Box(Modifier.padding(top = 7.dp).size(8.dp).background(s.color(), CircleShape))

/** A session in a list: when, how long, and what came out. */
@Composable
fun SessionRow(vm: MainViewModel, f: File, live: Boolean, label: String? = null, onOpen: () -> Unit) {
    val read by sessionOf(vm, f, live)
    val s = read.session
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open", onClick = onOpen).heightIn(min = 48.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        label?.let { Label(it) }
        Row {
            Text(SimpleDateFormat("HH:mm", Locale.US).format(logStart(f)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("  " + (if (isCapture(f)) "Capture" else s?.let(::length).orEmpty()), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
            Text("›", color = Palette.muted, style = MaterialTheme.typography.titleMedium)
        }
        val lines = s?.headline().orEmpty()
        lines.forEach { e ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dot(e.severity)
                Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
        }
        if (lines.isEmpty() && read.done && !isCapture(f)) Text(if (s == null || s.empty) "No car connected" else "Connected, nothing tested", style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
    }
}

/** One session, as what happened in it. The single rows are one tap further. */
@Composable
fun SessionPage(vm: MainViewModel, f: File, live: Boolean, onBack: () -> Unit, onRows: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val withVin by vm.shareVin.on.collectAsStateWithLifecycle()
    val read by sessionOf(vm, f, live)
    val save = rememberSaver("text/csv")
    var said by rememberSaveable(f) { mutableStateOf<String?>(null) }
    val s = read.session
    Column(Modifier.fillMaxSize()) {
        BackRow("‹ Logs", SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(logStart(f)), onBack = onBack)
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            item {
                val size = "${f.length() / 1024} KB"
                Text(
                    if (s == null) (if (isCapture(f)) "Values around a trigger · $size" else if (read.done) "Nothing in this log" else "Reading…")
                    else listOfNotNull(length(s), s.adapter, s.app.ifEmpty { null }, "${s.rows} rows", size).joinToString(" · "),
                    color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                )
                Row {
                    TextButton(onClick = onRows, modifier = Modifier.heightIn(min = 48.dp)) { Text("All rows") }
                    if (vm.logAnalysis.supported && !isCapture(f) && !live) TextButton(onClick = { vm.connection.replay(f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Replay") }
                    Spacer(Modifier.weight(1f))
                    if (!live) TextButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete", color = Palette.bad) }
                }
            }
            itemsIndexed(s?.events.orEmpty()) { i, e ->
                if (i > 0) HorizontalDivider(color = Palette.line)
                EventRow(e)
            }
            item {
                Text(
                    if (withVin) "Goes out with the VIN and the Bluetooth address." else "Goes out without VIN and Bluetooth address.",
                    Modifier.padding(vertical = 10.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        // Above the buttons: at the end of a long session nobody would see it.
        said?.let { Text(it, Modifier.fillMaxWidth().background(Palette.card).padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium) }
        ActionBar {
            BarButton("Share", { vm.logger.flush(); shareLog(context, f) })
            BarButton("Download", {
                scope.launch { vm.logger.flush(); save(toGiveAway(context, listOf(f)).first()) { said = it ?: "It could not be saved" } }
            })
            // Only a log with wheel frames has something to analyse.
            if (vm.logAnalysis.supported && (s?.frames ?: 0) > 0) BarButton("Analyse drive", { vm.logger.flush(); vm.logAnalysis.analyse(f) }, main = true, weight = 1.3f)
        }
    }
    LaunchedEffect(said) { if (said != null) { delay(8_000); said = null } }
}

private const val FEW = 3

/** What happened and when. More than [FEW] details open with a tap. */
@Composable
private fun EventRow(e: LogBook.Event) {
    var open by remember(e) { mutableStateOf(false) }
    val more = e.details.size > FEW
    Row(
        Modifier.fillMaxWidth().then(if (more) Modifier.clickable { open = !open } else Modifier).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(e.timeMs)), Modifier.width(66.dp).padding(top = 3.dp), style = Mono, color = Palette.muted, maxLines = 1)
        Dot(e.severity)
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            (if (open) e.details else e.details.take(FEW)).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
            if (more) Text(if (open) "Less" else "${e.details.size - FEW} more", color = Palette.accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
