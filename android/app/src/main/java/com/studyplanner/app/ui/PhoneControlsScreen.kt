package com.studyplanner.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.studyplanner.app.phone.ShakeSensitivity
import com.studyplanner.app.phone.ShakeState

/** More > Phone controls: gestures and other phone features, each switched on here. */
@Composable
fun PhoneControlsScreen(vm: MainViewModel, modifier: Modifier) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoHeader("Phone controls")
        ShakeTorchTile(vm)
        Text(
            "More controls will be added here.",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ShakeTorchTile(vm: MainViewModel) {
    val config by vm.phoneControls.collectAsStateValue()
    val state by vm.shakeState.collectAsStateValue()
    BentoTile(Modifier.fillMaxWidth(), Bento.Lemon) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.FlashlightOn, contentDescription = null)
            Column(Modifier.weight(1f)) {
                TileLabel("Gesture")
                Text("Shake for flashlight", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            }
            Switch(
                checked = config.shakeTorch,
                onCheckedChange = { on -> vm.updatePhoneControls { it.copy(shakeTorch = on) } },
                colors = inkSwitchColors(),
            )
        }
        TileNote(
            "Shake the phone briskly, or chop it down twice, to switch the flashlight on. Do it again to " +
                "switch it off. Works from any screen, even with the app closed. One buzz means on, two mean off.",
        )
        if (config.shakeTorch) {
            statusText(state)?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
        } else if (state is ShakeState.Failed) {
            Text((state as ShakeState.Failed).reason, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }

        Column(Modifier.dimmed(!config.shakeTorch).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TileLabel("How hard to shake")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShakeSensitivity.entries.forEach { s ->
                        Pill(
                            s.label,
                            selected = config.shakeSensitivity == s,
                            onClick = { if (config.shakeTorch) vm.updatePhoneControls { it.copy(shakeSensitivity = s) } },
                        )
                    }
                }
                TileNote("Gentle reacts to lighter shakes but may switch on by accident. Firm needs a hard shake.")
            }
            OptionRow(
                "With the screen off",
                "Keeps working while the phone is asleep. Uses more battery: the phone stays partly awake to feel the shake.",
                checked = config.shakeScreenOff,
                enabled = config.shakeTorch,
            ) { on -> vm.updatePhoneControls { it.copy(shakeScreenOff = on) } }
            OptionRow(
                "Not in a pocket",
                "Ignores shakes while the top of the screen is covered, so walking or running doesn't switch it on.",
                checked = config.shakePocketGuard,
                enabled = config.shakeTorch,
            ) { on -> vm.updatePhoneControls { it.copy(shakePocketGuard = on) } }
        }
    }
}

@Composable
private fun OptionRow(title: String, note: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            TileNote(note)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange, colors = inkSwitchColors())
    }
}

private fun statusText(state: ShakeState): String? = when (state) {
    ShakeState.Off -> "Starting…"
    ShakeState.Ready -> "Ready: shake to try it"
    is ShakeState.Paused -> state.why
    is ShakeState.Failed -> state.reason
}
