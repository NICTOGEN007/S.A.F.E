package com.studyplanner.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.studyplanner.app.ai.local.KnownModels
import com.studyplanner.app.ai.local.ModelSlot
import com.studyplanner.app.ai.local.ModelState
import com.studyplanner.app.ai.local.TransferState

/**
 * Settings > On-phone AI. The master switch is off until it is turned on, and while it is off this card shows nothing
 * else, the model is never loaded and no other screen offers anything from it. Real profile only (the caller checks).
 */
@Composable
internal fun OnPhoneAiSettings(vm: MainViewModel) {
    val settings by vm.aiSettings.collectAsStateValue()
    val installed by vm.localAi.store.installed.collectAsStateValue()
    val transfer by vm.localAi.store.transfer.collectAsStateValue()
    val modelState by vm.localAi.modelState.collectAsStateValue()
    val test by vm.aiTest.collectAsStateValue()
    val context = LocalContext.current

    // The system file picker. Android has no type for .litertlm, so any file can be picked and the name is checked.
    var importFor = ModelSlot.CHAT
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        vm.cancelPickerTrip()
        if (uri != null) vm.localAi.importModel(uri, importFor)
    }
    fun import(slot: ModelSlot) {
        importFor = slot
        vm.expectPickerTrip() // the picker is another screen; it must not lock the app on the way
        picker.launch(arrayOf("*/*"))
    }
    fun openPage(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    val busy = transfer is TransferState.Running
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("On-phone AI", fontWeight = FontWeight.Bold)
                    Text(
                        "Small models that run on this phone, with no internet: answers in Ask when your PC isn't " +
                            "connected, reminders by asking, a summary of the news brief, and help with vault notes. " +
                            "Off by default. While it is off nothing is loaded and none of these buttons appear.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.enabled, onCheckedChange = { vm.localAi.setEnabled(it) })
            }

            if (settings.enabled) {
                ModelRow(
                    title = "Chat model: Qwen3.5 0.8B",
                    note = "Answers in Ask, the news brief, article and note summaries. Import your own fine-tune (4-bit, about 0.5 GB), " +
                        "or download Google's ready-made build to try it.",
                    slot = ModelSlot.CHAT, installed = installed, source = vm.localAi.store.sourceName(ModelSlot.CHAT), busy = busy,
                    onDelete = { vm.localAi.deleteModel(ModelSlot.CHAT) },
                ) {
                    KnownModels.forSlot(ModelSlot.CHAT)?.let { m ->
                        OutlinedButton(onClick = { vm.localAi.store.startDownload(m) }, enabled = !busy) { Text("Download ${formatSize(m.sizeBytes)}") }
                    }
                    OutlinedButton(onClick = { import(ModelSlot.CHAT) }, enabled = !busy) { Text("Import") }
                }
                ModelRow(
                    title = "Action model: FunctionGemma 270M",
                    note = "Turns \"remind me to ...\" into a reminder when the built-in rules can't read it. Your own fine-tune " +
                        "(8-bit, about 0.3 GB); Google's example build is there to try the flow. Not used for chat.",
                    slot = ModelSlot.ACTION, installed = installed, source = vm.localAi.store.sourceName(ModelSlot.ACTION), busy = busy,
                    onDelete = { vm.localAi.deleteModel(ModelSlot.ACTION) },
                ) {
                    KnownModels.forSlot(ModelSlot.ACTION)?.let { m ->
                        OutlinedButton(onClick = { vm.localAi.store.startDownload(m) }, enabled = !busy) { Text("Download ${formatSize(m.sizeBytes)}") }
                    }
                    OutlinedButton(onClick = { import(ModelSlot.ACTION) }, enabled = !busy) { Text("Import") }
                }

                TransferStatus(transfer, onCancel = { vm.localAi.store.cancelTransfer() }, onDismiss = { vm.localAi.store.clearFailure() })

                Text(
                    "Only one model is in memory at a time. Use Wi-Fi for a download and keep the app open; if it is interrupted, Download " +
                        "carries on from where it stopped. The first start of the chat model on the GPU can take a while.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SwitchRow("Answer in Ask when offline", "When your PC can't be reached, type a question or say \"remind me to ...\".", settings.offlineAsk) { vm.localAi.setOfflineAsk(it) }
                SwitchRow("Summary of the news brief", "A \"Today in brief\" tile, and Summarize when reading a story.", settings.briefSummary) { vm.localAi.setBriefSummary(it) }
                SwitchRow("Notes helper", "Summarize, or ask about, a note in the vault. The note stays on this phone.", settings.notesHelper) { vm.localAi.setNotesHelper(it) }

                val chatReady = ModelSlot.CHAT in installed
                val actionReady = ModelSlot.ACTION in installed
                val idle = !busy && modelState != ModelState.Generating && modelState != ModelState.Loading
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.testModel(ModelSlot.CHAT) }, enabled = chatReady && idle) { Text("Test chat") }
                    OutlinedButton(onClick = { vm.testModel(ModelSlot.ACTION) }, enabled = actionReady && idle) { Text("Test action") }
                }
                Text(
                    when (modelState) {
                        ModelState.Unloaded -> "Not loaded"
                        ModelState.Loading -> "Loading…"
                        ModelState.Ready -> "Loaded; frees itself after 2 minutes"
                        ModelState.Generating -> "Working…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                test?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (!chatReady && !actionReady) {
                    Text(
                        "Download or import a model above. Nothing runs until one is in place.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "The model loads only when you use a feature, only while this app is open, and is let go after 2 minutes " +
                        "idle, when the app locks, and when you leave it. Note text is never saved or logged. Delete a model to free its storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModelRow(
    title: String,
    note: String,
    slot: ModelSlot,
    installed: Map<ModelSlot, Long>,
    source: String?,
    busy: Boolean,
    onDelete: () -> Unit,
    actions: @Composable () -> Unit,
) {
    val size = installed[slot]
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title + if (size != null) " · installed (${formatSize(size)})" else "", fontWeight = FontWeight.Medium)
        if (source != null) Text(source, style = MaterialTheme.typography.bodySmall)
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (size == null) actions() else OutlinedButton(onClick = onDelete, enabled = !busy) { Text("Delete") }
        }
    }
}

@Composable
private fun SwitchRow(title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
private fun TransferStatus(state: TransferState, onCancel: () -> Unit, onDismiss: () -> Unit) {
    when (state) {
        TransferState.Idle -> Unit
        is TransferState.Running -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = state.slot.title.lowercase()
            Text(
                when {
                    state.verifying -> "Checking $label…"
                    state.importing -> "Importing $label: ${formatSize(state.doneBytes)}" + if (state.totalBytes > 0) " of ${formatSize(state.totalBytes)}" else ""
                    else -> "Downloading $label: ${formatSize(state.doneBytes)} of ${formatSize(state.totalBytes)}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (state.verifying || state.totalBytes <= 0) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { (state.doneBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            if (!state.verifying) OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
        is TransferState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}
