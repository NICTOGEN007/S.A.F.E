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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.studyplanner.app.phone.QuickCamera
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
import com.studyplanner.app.phone.ShakeAutoOff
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
        TwistCameraTile(vm)
        ShakeLockTile(vm)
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
            statusText(state, "Ready: shake to try it")?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TileLabel("Turn off by itself")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShakeAutoOff.entries.forEach { a ->
                        Pill(
                            a.label,
                            selected = config.shakeAutoOff == a,
                            onClick = { if (config.shakeTorch) vm.updatePhoneControls { it.copy(shakeAutoOff = a) } },
                            hPad = 13.dp,
                        )
                    }
                }
                TileNote("Only when a shake turned it on, so a forgotten light doesn't drain the battery. Switched on from quick settings, it stays on.")
            }
            OptionRow(
                "Shake with the screen off",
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
private fun TwistCameraTile(vm: MainViewModel) {
    val context = LocalContext.current
    val config by vm.phoneControls.collectAsStateValue()
    val state by vm.twistState.collectAsStateValue()
    var overLock by remember { mutableStateOf(QuickCamera.canOpenOverLockScreen(context)) }
    LifecycleResumeEffect(Unit) { overLock = QuickCamera.canOpenOverLockScreen(context); onPauseOrDispose {} }

    BentoTile(Modifier.fillMaxWidth(), Bento.Sky) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.ScreenRotation, contentDescription = null)
            Column(Modifier.weight(1f)) {
                TileLabel("Gesture")
                Text("Twist for vault camera", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            }
            Switch(
                checked = config.twistCamera,
                onCheckedChange = { on -> vm.updatePhoneControls { it.copy(twistCamera = on) } },
                colors = inkSwitchColors(),
            )
        }
        TileNote(
            "Twist your wrist quickly twice, like turning a door handle, to open the vault camera. On the lock screen " +
                "it opens straight over it; S.A.F.E stays locked and the camera can only add to the vault. While you're " +
                "using another app, Android shows a banner instead: tap it to open the camera.",
        )
        if (config.twistCamera) {
            statusText(state, "Ready: twist twice to try it")?.let {
                Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            if (!overLock) {
                Text(
                    "Android isn't letting S.A.F.E open the camera over the lock screen, so you'll get a banner to tap.",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = { runCatching { context.startActivity(QuickCamera.fullScreenSettings(context)) } }) {
                    Text("Allow it", color = Bento.Ink)
                }
            }
        } else if (state is ShakeState.Failed) {
            Text((state as ShakeState.Failed).reason, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.dimmed(!config.twistCamera).padding(top = 10.dp)) {
            OptionRow(
                "Twist with the screen off",
                "Twist to wake the phone straight into the camera. Uses more battery: the phone stays partly awake to feel it.",
                checked = config.twistScreenOff,
                enabled = config.twistCamera,
            ) { on -> vm.updatePhoneControls { it.copy(twistScreenOff = on) } }
        }
    }
}

@Composable
private fun ShakeLockTile(vm: MainViewModel) {
    val config by vm.phoneControls.collectAsStateValue()
    BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Lock, contentDescription = null)
            Column(Modifier.weight(1f)) {
                TileLabel("Gesture")
                Text("Shake to lock", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            }
            Switch(
                checked = config.shakeLock,
                onCheckedChange = { on -> vm.updatePhoneControls { it.copy(shakeLock = on) } },
                colors = inkSwitchColors(),
            )
        }
        TileNote(
            "Shake the phone while S.A.F.E is open and it locks at once, for when someone takes it out of your hand. " +
                "It only listens while the app is on screen, so it uses no battery otherwise. While it does, a shake " +
                "locks the app instead of switching the flashlight. It uses the shake strength set above.",
        )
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

private fun statusText(state: ShakeState, ready: String): String? = when (state) {
    ShakeState.Off -> "Starting…"
    ShakeState.Ready -> ready
    is ShakeState.Paused -> state.why
    is ShakeState.Failed -> state.reason
}
