package com.stave.ui.notation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.data.audio.BleMidiDevice
import com.stave.ui.components.SubtleText

/**
 * MIDI keyboards: which are connected, finding Bluetooth ones, how step entry works, and
 * recording in real time while the score plays.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MidiSheet(vm: NotationViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val midi = vm.midi
    val connected by midi.connected.collectAsStateWithLifecycle()
    val found = remember { mutableStateListOf<BleMidiDevice>() }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { midi.stopScan() } }

    fun scan() {
        found.clear()
        scanning = true
        status = null
        midi.scanBluetooth({ d -> if (found.none { it.address == d.address }) found += d }) {
            scanning = false
            if (found.isEmpty()) status = "No Bluetooth MIDI devices found. Make sure yours is switched on and in pairing mode."
        }
    }
    val bluetoothPermissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) scan() else status = "Stave needs permission to find nearby devices to use a Bluetooth keyboard."
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("MIDI keyboard", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (!midi.available) {
                Text("This phone doesn't support MIDI devices.", style = SubtleText)
                Spacer(Modifier.height(24.dp))
                return@Column
            }
            if (connected.isEmpty()) {
                Text("No keyboard connected. Plug one in with a USB cable (through an adapter if needed)" + if (midi.bluetoothSupported) ", or find a Bluetooth one below." else ".", style = SubtleText)
            } else {
                connected.forEach { Text("● $it", style = MaterialTheme.typography.bodyLarge) }
                Text("In note input, each key you play is written at the cursor in the chosen note value; keys played together make a chord.", style = SubtleText)
            }
            if (midi.bluetoothSupported) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        val ok = bluetoothPermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
                        if (ok) scan() else askBluetooth.launch(bluetoothPermissions)
                    }, enabled = !scanning) { Text("Find Bluetooth keyboards") }
                    if (scanning) CircularProgressIndicator(Modifier.padding(start = 12.dp).height(20.dp), strokeWidth = 2.dp)
                }
                found.forEach { d ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(d.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            status = "Connecting to ${d.name}…"
                            midi.connectBluetooth(d.address) { ok -> status = if (ok) null else "Couldn't connect to ${d.name}." }
                        }) { Text("Connect") }
                    }
                }
            }
            status?.let { Text(it, style = SubtleText) }
            Text("Record", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            Text("Plays the score from the start of the cursor's bar after a bar of clicks, and writes what you play into this staff (both hands for piano). Press Stop when you're done.", style = SubtleText)
            Button(onClick = { onDismiss(); vm.startRecording() }, enabled = connected.isNotEmpty()) { Text("Record") }
            Spacer(Modifier.height(24.dp))
        }
    }
}
