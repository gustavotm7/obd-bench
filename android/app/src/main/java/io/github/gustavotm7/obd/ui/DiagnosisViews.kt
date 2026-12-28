package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.gustavotm7.obd.workflows.Cause
import io.github.gustavotm7.obd.workflows.Fact
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity

/**
 * The result of a test as a fault finding plan: what is wrong, the values against their limits, the probable causes
 * with test and repair, how to verify it, and in one line each what is ruled out. The rest is behind "Details".
 */
@Composable
fun Results(findings: List<Finding>, compared: @Composable () -> Unit) {
    val verdict = findings.firstOrNull() ?: return
    val (open, fine) = findings.drop(1).partition { it.severity == Severity.BAD || it.severity == Severity.WARN }
    SectionCard {
        Text(sevLabel(verdict.severity).uppercase(), color = sevColor(verdict.severity), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        Text(verdict.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        if (verdict.detail.isNotEmpty()) Text(verdict.detail, style = MaterialTheme.typography.bodyMedium)
        FactTable(verdict.facts)
    }
    if (verdict.causes.isNotEmpty()) SectionCard { CauseList(verdict.causes, verdict.verify) }
    // The same causes twice say nothing new.
    val said = mutableSetOf(verdict.causes)
    open.forEach { f ->
        Column {
            FindingRow(f)
            Column(Modifier.padding(start = 4.dp)) { FactTable(f.facts); if (f.causes.isNotEmpty() && said.add(f.causes)) CauseList(f.causes, f.verify) }
        }
    }
    compared()
    var all by rememberSaveable { mutableStateOf(false) }
    if (all || verdict.severity == Severity.OK && open.isEmpty() && verdict.facts.isEmpty()) return fine.forEach { FindingRow(it); FactTable(it.facts) }
    fine.filter { it.severity == Severity.OK }.forEach { f ->
        Row(Modifier.fillMaxWidth()) {
            Text("✓", Modifier.width(22.dp), color = Palette.ok, fontWeight = FontWeight.SemiBold)
            Text(f.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (fine.any { it.severity == Severity.INFO || it.detail.isNotEmpty() || it.facts.isNotEmpty() })
        TextButton(onClick = { all = true }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Details") }
}

/** Name, value, limit. */
@Composable
fun FactTable(facts: List<Fact>) {
    if (facts.isEmpty()) return
    val small = MaterialTheme.typography.labelMedium
    Column(Modifier.padding(top = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("", Modifier.weight(1.15f), style = small)
            Text("Measured", Modifier.weight(1.1f), color = Palette.muted, style = small, textAlign = TextAlign.End)
            Text("Limit", Modifier.weight(0.8f), color = Palette.muted, style = small, textAlign = TextAlign.End)
        }
        facts.forEach { f ->
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Palette.line)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(f.name, Modifier.weight(1.15f), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                Text(f.value, Modifier.weight(1.1f), color = if (f.ok == false) Palette.bad else Palette.ink, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
                Text(f.spec, Modifier.weight(0.8f), color = Palette.muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
            }
        }
    }
}

/** The probable causes in the order to check them. */
@Composable
fun CauseList(causes: List<Cause>, verify: String = "") {
    if (causes.isEmpty()) return
    Label(if (causes.size == 1) "Probable cause" else "Probable causes, in this order")
    causes.forEachIndexed { i, c ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            if (causes.size > 1) Text("${i + 1}", Modifier.width(22.dp), color = Palette.accent, fontWeight = FontWeight.SemiBold)
            Column(Modifier.weight(1f)) {
                Text(c.name, fontWeight = FontWeight.SemiBold)
                Line("Test", c.test)
                if (c.repair.isNotEmpty()) Line("Repair", c.repair)
            }
        }
    }
    if (verify.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(top = 10.dp, bottom = 2.dp), color = Palette.line)
        Line("Verify", verify)
    }
}

@Composable
private fun Line(what: String, text: String) = Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
    Text(what, Modifier.width(52.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
}
