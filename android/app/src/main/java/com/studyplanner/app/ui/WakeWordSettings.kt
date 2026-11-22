package com.studyplanner.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.studyplanner.app.ai.WakeState
import com.studyplanner.app.ai.WakeWordConfig

/** Settings card for the hands-free wake word (see [com.studyplanner.app.ai.WakeWordService]). Real profile only. */
@Composable
fun WakeWordSection(vm: MainViewModel) {
    val config by vm.wakeConfig.collectAsStateValue()
    val state by vm.wakeState.collectAsStateValue()
    val context = LocalContext.current
    var keyDraft by remember(config.accessKey) { mutableStateOf(config.accessKey) }
    var menuOpen by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // Re-read what's been allowed after each permission screen closes.
    var permissionsTick by remember { mutableStateOf(0) }
    val phonePermissions = listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS)
    val phoneAllowed = remember(permissionsTick) {
        phonePermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }
    val overlayAllowed = remember(permissionsTick) { Settings.canDrawOverlays(context) }
    val askPhone = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionsTick++ }
    val askOverlay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permissionsTick++ }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.refreshWakeWord() }
    val pickWord = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            message = if (vm.importWakeWord(uri)) "Custom word imported." else "Couldn't read that file. It should be a .ppn made for Android."
        }
    }

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Wake word", fontWeight = FontWeight.Bold)
                    Text(
                        "Say the word to ask the assistant, even with the phone idle or locked. Detection runs on the phone; " +
                            "nothing is sent until the word is heard.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { on ->
                        message = null
                        vm.updateWakeWord { it.copy(enabled = on) }
                        if (on) micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    },
                )
            }

            GlassField(
                keyDraft, { keyDraft = it.trim() }, "Picovoice AccessKey",
                Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
            )
            Text(
                "Free at console.picovoice.ai. It stays on this phone, encrypted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column {
                    OutlinedButton(onClick = { menuOpen = true }) {
                        Text(if (config.customWord) "Custom word" else config.keyword.lowercase().replace('_', ' '))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        WakeWordConfig.BUILT_IN.forEach { word ->
                            DropdownMenuItem(
                                text = { Text(word.lowercase().replace('_', ' ')) },
                                onClick = {
                                    menuOpen = false
                                    vm.updateWakeWord { it.copy(keyword = word, customWord = false) }
                                },
                            )
                        }
                    }
                }
                OutlinedButton(onClick = { vm.expectPickerTrip(); pickWord.launch(arrayOf("*/*")) }) { Text("Import .ppn") }
            }

            Text("Sensitivity: ${(config.sensitivity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = config.sensitivity,
                onValueChange = { v -> vm.updateWakeWord(save = false) { it.copy(sensitivity = v) } },
                onValueChangeFinished = { vm.updateWakeWord { it } },
            )
            Text(
                "Higher catches the word more often but also mishears more.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Voice commands", fontWeight = FontWeight.Bold)
                    Text(
                        "After the wake word: \"open WhatsApp\", \"call Ahmed\", \"text Sara saying I'm late\", \"set a timer for 5 minutes\", " +
                            "\"flashlight on\", \"pause the music\", \"search for ...\". Anything else goes to the assistant.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = config.commands, onCheckedChange = { on -> vm.updateWakeWord { it.copy(commands = on) } })
            }
            if (config.commands) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!phoneAllowed) {
                        OutlinedButton(onClick = { askPhone.launch(phonePermissions.toTypedArray()) }) { Text("Allow calls & texts") }
                    }
                    if (!overlayAllowed) {
                        OutlinedButton(onClick = {
                            askOverlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        }) { Text("Allow opening apps") }
                    }
                }
                Text(
                    "Calls and texts go only to saved contacts, and the assistant asks you to say yes first. " +
                        "Opening apps, timers and searches from the background need \"display over other apps\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (keyDraft != config.accessKey) {
                Button(onClick = { message = null; vm.updateWakeWord { it.copy(accessKey = keyDraft) } }) { Text("Save key") }
            }

            val status = when (val s = state) {
                WakeState.Off -> if (config.enabled && !config.hasKey) "Add your AccessKey to start." else null
                WakeState.Listening -> "Listening for \"${config.label}\"."
                is WakeState.Paused -> "Paused: ${s.why}."
                WakeState.Working -> "Heard you."
                is WakeState.Failed -> s.reason
            }
            (message ?: status)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state is WakeState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                "Anyone who says the word near the phone can ask the assistant, even when the app is locked. " +
                    "Voice questions asked this way aren't saved on the phone. The microphone is released while the app " +
                    "is open or a lecture is recording. After a restart, open the app once to turn it back on.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
