package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.history.CarHistory
import io.github.gustavotm7.obd.history.Compared
import io.github.gustavotm7.obd.history.Comparison
import io.github.gustavotm7.obd.history.Measure
import io.github.gustavotm7.obd.history.Run
import io.github.gustavotm7.obd.util.plural
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun day(ms: Long) = SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(ms))

private fun color(c: Compared.Change): Color = when (c) {
    Compared.Change.BETTER -> Palette.ok
    Compared.Change.WORSE -> Palette.warn
    Compared.Change.DIFFERENT -> Palette.accent
    Compared.Change.SAME -> Palette.ink
}

/** "Before “new axle”", "Usual (6 times)", "Last time, 20 Dec 2026". */
private fun Comparison.title() = when (with) {
    Comparison.With.BEFORE_REPAIR -> "Before “${repairs.joinToString(", ") { it.text }}”"
    Comparison.With.USUAL -> "Usual (${runs.size} times)"
    Comparison.With.LAST_TIME -> "Last time, ${day(runs.last().timeMs)}"
}

/** Under the result of a test: the same numbers from before, and from now. */
@Composable
fun ComparedCard(vm: MainViewModel, run: Run) {
    val st by vm.history.state.collectAsStateWithLifecycle()
    if (run !in st.history.runs || run.values.isEmpty()) return
    val c = st.history.compare(run)
    var noting by rememberSaveable { mutableStateOf(false) }
    if (c == null) return Text("Kept as the first numbers of this car, for comparison.", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    SectionCard {
        ComparedRow("", c.title(), "Now", Palette.muted)
        c.rows.forEach { r -> ComparedRow(r.measure.title, r.measure.text(r.before), r.measure.text(r.now), color(r.change), strong = r.change != Compared.Change.SAME) }
        if (c.rows.all { it.change == Compared.Change.SAME }) Text("No change beyond the usual scatter.", Modifier.padding(top = 4.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        c.repairs.lastOrNull()?.takeIf { it.fixed == null }?.let { r -> Ask("Did “${r.text}” fix it?", "Yes", "No") { yes -> vm.history.outcome(r, yes) } }
        // Before or after a repair decides what "before" is. Said once, here, where it matters.
        if (noting) RepairField(onClose = { noting = false }) { vm.history.repaired(it, run.timeMs - 1); noting = false }
        else if (c.with != Comparison.With.BEFORE_REPAIR) TextButton(onClick = { noting = true }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Repaired something since then?") }
    }
}

@Composable
private fun ComparedRow(what: String, before: String, now: String, color: Color, strong: Boolean = false) = Row(
    Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val style = MaterialTheme.typography.bodyMedium
    Text(what, Modifier.weight(1.3f), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Text(before, Modifier.weight(1f), color = Palette.muted, style = if (what.isEmpty()) MaterialTheme.typography.bodySmall else style, textAlign = TextAlign.End)
    Text(now, Modifier.weight(0.8f), color = color, style = if (what.isEmpty()) MaterialTheme.typography.bodySmall else style, textAlign = TextAlign.End, fontWeight = if (strong) FontWeight.SemiBold else null)
}

/** One question, two answers, in one line. */
@Composable
fun Ask(question: String, yes: String, no: String, onAnswer: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(question, Modifier.weight(1f), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    for ((label, answer) in listOf(yes to true, no to false)) TextButton(onClick = { onAnswer(answer) }, modifier = Modifier.heightIn(min = 44.dp)) { Text(label) }
}

/** Whether a result was right, for the improvement of the app: a tap, and a word on it if it was wrong. */
@Composable
fun RateResult(rated: String?, onRate: (Boolean, String) -> Unit) {
    var wrong by rememberSaveable { mutableStateOf(false) }
    when {
        rated != null -> Text("Noted: $rated", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        wrong -> NoteField("What was it really? (optional)", emptyAllowed = true, onClose = { wrong = false }) { onRate(false, it) }
        else -> Ask("Was this result right?", "Right", "Wrong") { if (it) onRate(true, "") else wrong = true }
    }
}

@Composable
private fun RepairField(onClose: () -> Unit, onSave: (String) -> Unit) = NoteField("What was repaired or changed?", emptyAllowed = false, onClose, onSave)

@Composable
private fun NoteField(label: String, emptyAllowed: Boolean, onClose: () -> Unit, onSave: (String) -> Unit) = Column {
    var text by rememberSaveable { mutableStateOf("") }
    val ready = emptyAllowed || text.isNotBlank()
    OutlinedTextField(
        text, { text = it }, Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text(label) }, singleLine = true, shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { if (ready) onSave(text) }),
    )
    Row {
        TextButton(onClick = { onSave(text) }, enabled = ready, modifier = Modifier.heightIn(min = 44.dp)) { Text("Save") }
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 44.dp)) { Text("Cancel", color = Palette.muted) }
    }
}

/** All tests of this car over the time, with its repairs. */
@Composable
fun HistoryScreen(vm: MainViewModel) {
    val st by vm.history.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    LaunchedEffect(scan.vin, session) { vm.history.load() }
    val context = LocalContext.current
    val h = st.history
    var noting by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                st.car == null -> Text("The car is not known yet: connect to it. If it does not tell its VIN, scan the plate on the Car details page.", color = Palette.muted)
                h.runs.isEmpty() -> Text("Every guided test keeps its numbers here, and compares them with those from before.", color = Palette.muted)
            }
            if (noting) SectionCard { RepairField(onClose = { noting = false }) { vm.history.repaired(it); noting = false } }
            // The test that was done last comes first.
            h.runs.asReversed().map { it.test }.distinct().forEach { TestCard(vm, h, it) }
            if (h.repairs.isNotEmpty()) SectionCard {
                Label("Repairs")
                h.repairs.asReversed().forEach { r ->
                    EntryRow(day(r.timeMs), r.text + when (r.fixed) { true -> " · fixed it"; false -> " · did not fix it"; null -> "" }) { vm.history.remove(r) }
                    if (r.fixed == null) Ask("Did it fix the fault?", "Yes", "No") { yes -> vm.history.outcome(r, yes) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (st.car != null) ActionBar {
            BarButton("Note a repair", { noting = true }, 1.4f, main = true, enabled = !noting)
            BarButton("Share", { shareText(context, "Car history", h.toText(vm.profile.displayName)) }, enabled = !h.isEmpty)
        }
    }
}

/** One test: its numbers as curves; a tap shows each run. */
@Composable
private fun TestCard(vm: MainViewModel, h: CarHistory, test: WorkflowId) {
    var open by rememberSaveable(test) { mutableStateOf(false) }
    val runs = h.of(test)
    val last = runs.last()
    val c = h.compare(last)
    SectionCard(Modifier.clickable(onClickLabel = "Every run") { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Tools.of(test).label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("${plural(runs.size, "time")} · ${day(last.timeMs)}", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        }
        Text(last.title, color = sevColor(last.severity), style = MaterialTheme.typography.bodySmall)
        // In the order of the measures, also those that the last run left out.
        Measure.entries.filter { m -> runs.any { m in it.values } }.forEach { m ->
            val points = runs.mapNotNull { r -> r.values[m]?.let { r.timeMs to it } }
            val row = c?.rows?.firstOrNull { it.measure == m }
            Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(m.title, Modifier.weight(1.2f), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                Curve(points, h.repairs.map { it.timeMs }, m, Modifier.weight(1f).height(26.dp))
                Text(m.text(points.last().second), Modifier.width(86.dp), color = row?.let { color(it.change) } ?: Palette.ink, textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (open) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Palette.line)
            runs.asReversed().forEach { r ->
                EntryRow(day(r.timeMs), r.title + if (r.values.isEmpty()) "" else "\n" + r.values.entries.sortedBy { it.key }.joinToString(" · ") { (m, v) -> m.text(v) }) { vm.history.remove(r) }
            }
        }
    }
}

@Composable
private fun EntryRow(day: String, text: String, onRemove: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
        Text(day, color = Palette.muted, style = MaterialTheme.typography.labelSmall)
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
    TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = 44.dp)) { Text("Remove", color = Palette.muted) }
}

/** One value after the other, at even distances; a repair is a line between two of them. */
@Composable
private fun Curve(points: List<Pair<Long, Double>>, repairs: List<Long>, m: Measure, modifier: Modifier) = Canvas(modifier) {
    if (points.size < 2) return@Canvas
    val values = points.map { it.second }
    // At least as high as what counts as the same, so that chance does not look like a mountain range.
    val middle = (values.max() + values.min()) / 2
    val span = maxOf(values.max() - values.min(), 2 * m.noise)
    val r = 2.5.dp.toPx()
    fun at(i: Int) = Offset(r + (size.width - 2 * r) * i / (points.size - 1), (size.height / 2 - (values[i] - middle) / span * (size.height - 2 * r)).toFloat())
    for (t in repairs) {
        val next = points.indexOfFirst { it.first > t }
        if (next > 0) ((at(next - 1).x + at(next).x) / 2).let { x -> drawLine(Palette.warn, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5.dp.toPx()) }
    }
    val path = Path().apply { points.indices.forEach { i -> at(i).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
    drawPath(path, Palette.accent, style = Stroke(width = 1.5.dp.toPx()))
    drawCircle(Palette.ink, r, at(points.size - 1))
}

/** Everything as text, newest first: to send, or to look at on a computer. */
private fun CarHistory.toText(car: String): String {
    val lines = runs.map { r -> r.timeMs to "${day(r.timeMs)}  ${Tools.of(r.test).label}: ${r.title}" + r.values.entries.sortedBy { it.key }.joinToString("") { (m, v) -> "\n    ${m.title}: ${m.text(v)}" } } +
        repairs.map { it.timeMs to "${day(it.timeMs)}  Repair: ${it.text}" }
    return "$car, history\n\n" + lines.sortedByDescending { it.first }.joinToString("\n") { it.second }
}
