package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
fun SetupRow(setup: Setup, where: String, onSave: (Setup) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { editing = true }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (setup.isEmpty) "Setup: sensor, spacer, air gap, ring?" else setup.text(), Modifier.weight(1f).padding(end = 12.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        Text(if (setup.isEmpty) "Note" else "Change", color = Palette.accent, style = MaterialTheme.typography.labelLarge)
    }
    if (editing) SetupDialog(setup, where, onClose = { editing = false }) { editing = false; onSave(it) }
}

@Composable
private fun SetupDialog(old: Setup, where: String, onClose: () -> Unit, onSave: (Setup) -> Unit) {
    fun typed(v: Double?) = v?.let { numberShown(it, "mm", if (unitShown("mm") == "mm") null else 3) }.orEmpty()
    var sensor by remember { mutableStateOf(old.sensor) }
    var spacer by remember { mutableStateOf(typed(old.spacerMm)) }
    var gap by remember { mutableStateOf(typed(old.airGapMm)) }
    var ring by remember { mutableStateOf(old.ring) }
    var note by remember { mutableStateOf(old.note) }
    fun mm(s: String) = s.replace(',', '.').toDoubleOrNull()?.let { valueTyped(it, "mm") }?.takeIf { it in 0.0..50.0 }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Palette.card,
        title = { Text("Setup at the rear left") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(where, color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
                Field(sensor, "Sensor (new, old, part number)") { sensor = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(spacer, "Spacer, ${unitShown("mm")} (0: none)", Modifier.weight(1f), number = true) { spacer = it }
                    Field(gap, "Measured air gap, ${unitShown("mm")}", Modifier.weight(1f), number = true) { gap = it }
                }
                Field(ring, "Axle / ring (old, new, cracked?)") { ring = it }
                Field(note, "Anything else") { note = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(Setup(sensor.trim(), mm(spacer), mm(gap), ring.trim(), note.trim())) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun Field(value: String, label: String, modifier: Modifier = Modifier.fillMaxWidth(), number: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, modifier, label = { Text(label) }, singleLine = true,
    keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
)
