package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.util.valueTyped
import io.github.gustavotm7.obd.wheels.Setup

/** What is fitted now, in one line; a tap changes it. */
@Composable
fun CurrentSetupRow(vm: MainViewModel) {
    val s by vm.setup.collectAsStateWithLifecycle()
    SetupRow(s, "Goes into this log and the next ones.", vm::saveSetup)
}

/** The fields open on the page itself: in a window of their own the keyboard would cover its buttons. */
@Composable
fun SetupRow(setup: Setup, where: String, onSave: (Setup) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    // The fields are longer than the screen: after them the page goes back to the line, to see what was saved.
    var saved by remember { mutableStateOf(false) }
    val here = remember { BringIntoViewRequester() }
    if (editing) return SetupFields(setup, where, onClose = { editing = false }) { editing = false; saved = true; onSave(it) }
    LaunchedEffect(saved) { if (saved) { here.bringIntoView(); saved = false } }
    Row(Modifier.bringIntoViewRequester(here).fillMaxWidth().clickable { editing = true }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (setup.isEmpty) "Setup: sensor, spacer, air gap, ring?" else setup.text(), Modifier.weight(1f).padding(end = 12.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        Text(if (setup.isEmpty) "Note" else "Change", color = Palette.accent, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SetupFields(old: Setup, where: String, onClose: () -> Unit, onSave: (Setup) -> Unit) = SectionCard {
    fun typed(v: Double?) = v?.let { numberShown(it, "mm", 3).trimEnd('0').trimEnd('.') }.orEmpty()
    fun mm(s: String) = s.replace(',', '.').toDoubleOrNull()?.let { valueTyped(it, "mm") }?.takeIf { it in 0.0..50.0 }
    var sensor by rememberSaveable { mutableStateOf(old.sensor) }
    var spacer by rememberSaveable { mutableStateOf(typed(old.spacerMm)) }
    var gap by rememberSaveable { mutableStateOf(typed(old.airGapMm)) }
    var ring by rememberSaveable { mutableStateOf(old.ring) }
    var note by rememberSaveable { mutableStateOf(old.note) }
    val save = { onSave(Setup(sensor.trim(), mm(spacer), mm(gap), ring.trim(), note.trim())) }
    Label("Setup at the rear left")
    Text(where, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Field(sensor, "Sensor (new, old, part number)") { sensor = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(spacer, "Spacer, ${unitShown("mm")}", Modifier.weight(1f), number = true) { spacer = it }
        Field(gap, "Air gap, ${unitShown("mm")}", Modifier.weight(1f), number = true) { gap = it }
    }
    Text("Spacer 0: none. The air gap as you measured it.", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Field(ring, "Axle / ring (old, new, cracked?)") { ring = it }
    Field(note, "Anything else", done = save) { note = it }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton("Save setup", save, Modifier.weight(1f))
        BigOutlinedButton("Cancel", onClose, Modifier.weight(1f))
    }
}

/** The keyboard goes on to the next field, and from the last one it saves ([done]). */
@Composable
private fun Field(value: String, label: String, modifier: Modifier = Modifier.fillMaxWidth(), number: Boolean = false, done: (() -> Unit)? = null, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, modifier.padding(top = 6.dp), label = { Text(label, maxLines = 1) }, singleLine = true, shape = RoundedCornerShape(12.dp),
    keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text, imeAction = if (done != null) ImeAction.Done else ImeAction.Next),
    keyboardActions = if (done != null) KeyboardActions(onDone = { done() }) else KeyboardActions.Default,
)
