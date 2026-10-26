@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.studyplanner.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Image
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.studyplanner.app.cloud.CloudConfig
import com.studyplanner.app.cloud.CloudType
import com.studyplanner.app.data.Profile
import com.studyplanner.app.data.Recording
import com.studyplanner.app.data.ScheduleSlot
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DAY_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

data class PermissionState(
    val mic: Boolean,
    val notifications: Boolean,
    val exactAlarm: Boolean,
)

private enum class Tab(val label: String) {
    Home("Home"), Schedule("Schedule"), Recordings("Recordings"), Vault("Vault"), Settings("Settings")
}

@Composable
fun AppScreen(
    vm: MainViewModel,
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
) {
    val profile by vm.activeProfile.collectAsStateValue()
    val decoy = profile == Profile.DECOY
    // The decoy is a plain study planner — no recordings tab, no recorder.
    val tabs = if (decoy) {
        listOf(Tab.Home, Tab.Schedule)
    } else {
        Tab.entries.toList()
    }

    var tab by remember { mutableStateOf(Tab.Home) }
    if (tab !in tabs) tab = Tab.Home
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = {
                            Icon(
                                when (t) {
                                    Tab.Home -> Icons.Default.Home
                                    Tab.Schedule -> Icons.Default.CalendarMonth
                                    Tab.Recordings -> Icons.Default.Mic
                                    Tab.Vault -> Icons.Default.Folder
                                    Tab.Settings -> Icons.Default.Settings
                                },
                                contentDescription = t.label,
                            )
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { inner ->
        val content = Modifier.padding(inner).fillMaxSize()
        when (tab) {
            Tab.Home ->
                if (decoy) DecoyHomeScreen(content)
                else HomeScreen(vm, permissions, onRequestPermissions, onOpenExactAlarmSettings, content)
            Tab.Schedule -> ScheduleScreen(vm, content)
            Tab.Recordings -> RecordingsScreen(vm, content)
            Tab.Vault -> VaultScreen(vm, content)
            Tab.Settings -> SettingsScreen(vm, content)
        }
    }
}

@Composable
private fun HomeScreen(
    vm: MainViewModel,
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    modifier: Modifier,
) {
    val armed by vm.armed.collectAsStateValue()
    val ready = permissions.mic && permissions.notifications

    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Study Planner", style = MaterialTheme.typography.headlineSmall)

        if (!ready) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Permissions needed", fontWeight = FontWeight.Bold)
                    if (!permissions.mic) Text("• Microphone")
                    if (!permissions.notifications) Text("• Notifications")
                    Button(onClick = onRequestPermissions) { Text("Grant") }
                }
            }
        }
        if (!permissions.exactAlarm) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Exact alarms off", fontWeight = FontWeight.Bold)
                    Text("Needed to start recordings exactly on time.")
                    OutlinedButton(onClick = onOpenExactAlarmSettings) { Text("Open settings") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Timetable", fontWeight = FontWeight.Bold)
                    Text(if (armed) "On — recording on schedule" else "Off")
                }
                Switch(checked = armed, enabled = ready, onCheckedChange = { vm.setArmed(it) })
            }
        }

        OutlinedButton(onClick = { vm.recordTestClip() }, enabled = ready) {
            Text("Record 10-second test")
        }

        AssistantCard()
    }
}

@Composable
private fun VaultScreen(vm: MainViewModel, modifier: Modifier) {
    val items by vm.vaultItems.collectAsStateValue()
    var viewing by remember { mutableStateOf<java.io.File?>(null) }
    var pendingExport by remember { mutableStateOf<com.studyplanner.app.data.VaultItem?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) vm.importFiles(uris) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val item = pendingExport
        if (uri != null && item != null) vm.exportItem(item, uri) {}
        pendingExport = null
    }

    Scaffold(
        modifier = modifier,
        floatingActionButton = {
            FloatingActionButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.Add, contentDescription = "Add files")
            }
        },
    ) { inner ->
        LazyColumn(Modifier.padding(inner).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Your files are encrypted on this phone. Images open here; other files can be exported.", style = MaterialTheme.typography.bodySmall)
            }
            if (items.isEmpty()) {
                item { Text("Vault is empty. Tap + to add images or files.") }
            }
            items(items, key = { it.id }) { it ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (it.isImage) Icons.Default.Image else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(it.name, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(formatSize(it.sizeBytes), style = MaterialTheme.typography.bodySmall)
                        }
                        if (it.isImage) {
                            IconButton(onClick = { vm.openImage(it) { f -> viewing = f } }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "View")
                            }
                        }
                        IconButton(onClick = { pendingExport = it; exportLauncher.launch(it.name) }) {
                            Icon(Icons.Default.Download, contentDescription = "Export")
                        }
                        IconButton(onClick = { vm.deleteVaultItem(it) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                }
            }
        }
    }

    viewing?.let { file ->
        ImageViewerDialog(file) {
            file.delete()
            viewing = null
        }
    }
}

@Composable
private fun ImageViewerDialog(file: java.io.File, onDismiss: () -> Unit) {
    val bitmap = remember(file) { decodeScaled(file.absolutePath, 2048) }
    Dialog(onDismissRequest = onDismiss) {
        Card {
            if (bitmap != null) {
                Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.padding(8.dp))
            } else {
                Text("Couldn't open image", Modifier.padding(24.dp))
            }
        }
    }
}

private fun decodeScaled(path: String, maxDim: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    while (largest / sample > maxDim) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(path, opts)
}

@Composable
private fun AssistantCard() {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.SmartToy, contentDescription = null)
            Column {
                Text("AI assistant", fontWeight = FontWeight.Bold)
                Text("Coming soon — your assistant will connect here.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SettingsScreen(vm: MainViewModel, modifier: Modifier) {
    val bitrate by vm.bitrate.collectAsStateValue()
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Recording quality", fontWeight = FontWeight.Bold)
            SingleChoiceSegmentedButtonRow {
                listOf(64, 96, 128).forEachIndexed { i, kbps ->
                    SegmentedButton(
                        selected = bitrate == kbps,
                        onClick = { vm.setBitrate(kbps) },
                        shape = SegmentedButtonDefaults.itemShape(i, 3),
                    ) { Text("$kbps kbps") }
                }
            }
            Text("Higher is clearer but larger. 128 kbps ≈ 58 MB/hour.", style = MaterialTheme.typography.bodySmall)
        }

        CloudSection(vm)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Security", fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { vm.lock() }) { Text("Lock now") }
            Text(
                "The app also locks automatically whenever it goes to the background.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun CloudSection(vm: MainViewModel) {
    var loaded by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var mobile by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        vm.loadCloudConfig { c ->
            enabled = c.type == CloudType.WEBDAV
            url = c.baseUrl; user = c.username; pass = c.password; mobile = c.allowMobileData
            loaded = true
        }
    }

    fun current() = CloudConfig(
        type = if (enabled) CloudType.WEBDAV else CloudType.NONE,
        baseUrl = url.trim(), username = user.trim(), password = pass,
        allowMobileData = mobile,
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Cloud backup (WebDAV)", fontWeight = FontWeight.Bold)
                Text("Nextcloud, a NAS, or your own server. Files are encrypted before upload.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it; status = null })
        }
        if (enabled && loaded) {
            OutlinedTextField(url, { url = it; status = null }, label = { Text("Server URL (folder)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it; status = null }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it; status = null }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = mobile, onCheckedChange = { mobile = it })
                Text("Upload on mobile data")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { status = "Testing…"; vm.testCloud(current()) { ok -> status = if (ok) "Connected ✓" else "Couldn't connect" } }) { Text("Test") }
                Button(onClick = { vm.saveCloudConfig(current()) { status = "Saved" } }) { Text("Save") }
            }
        }
        if (!enabled && loaded) {
            Button(onClick = { vm.saveCloudConfig(current()) { status = "Saved" } }) { Text("Save") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun ScheduleScreen(vm: MainViewModel, modifier: Modifier) {
    val slots by vm.slots.collectAsStateValue()
    val skipDates by vm.skipDates.collectAsStateValue()
    val context = LocalContext.current
    var editing by remember { mutableStateOf<ScheduleSlot?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    fun pickSkipDate() {
        val today = LocalDate.now()
        DatePickerDialog(
            context,
            { _, y, m, d -> vm.addSkipDate(LocalDate.of(y, m + 1, d).toEpochDay()) },
            today.year, today.monthValue - 1, today.dayOfMonth,
        ).show()
    }

    Scaffold(
        modifier = modifier,
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = null; showEditor = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add class")
            }
        },
    ) { inner ->
        LazyColumn(Modifier.padding(inner).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("Classes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            if (slots.isEmpty()) {
                item { Text("No classes yet. Tap + to add one.") }
            }
            items(slots, key = { it.id }) { slot ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(slot.label.ifBlank { "Class" }, fontWeight = FontWeight.Bold)
                            Text("${minuteToText(slot.startMinute)}–${minuteToText(slot.endMinute)}")
                            Text(daysText(slot.daysMask), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = slot.enabled, onCheckedChange = { vm.saveSlot(slot.copy(enabled = it)) })
                        IconButton(onClick = { editing = slot; showEditor = true }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit")
                        }
                        IconButton(onClick = { vm.deleteSlot(slot) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("Skip dates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("No recording on these days", style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { pickSkipDate() }) { Text("Add") }
                }
            }
            if (skipDates.isEmpty()) {
                item { Text("None — recording follows your class days.", style = MaterialTheme.typography.bodySmall) }
            }
            items(skipDates, key = { it.epochDay }) { date ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatEpochDay(date.epochDay))
                        IconButton(onClick = { vm.removeSkipDate(date) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove")
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        SlotEditorDialog(
            initial = editing,
            onDismiss = { showEditor = false },
            onSave = { vm.saveSlot(it); showEditor = false },
        )
    }
}

@Composable
private fun SlotEditorDialog(
    initial: ScheduleSlot?,
    onDismiss: () -> Unit,
    onSave: (ScheduleSlot) -> Unit,
) {
    val context = LocalContext.current
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var daysMask by remember { mutableStateOf(initial?.daysMask ?: 0) }
    var start by remember { mutableStateOf(initial?.startMinute ?: 9 * 60) }
    var end by remember { mutableStateOf(initial?.endMinute ?: 10 * 60) }

    fun pickTime(current: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> onPicked(h * 60 + m) }, current / 60, current % 60, false).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = daysMask != 0 && end > start,
                onClick = {
                    onSave(
                        (initial ?: ScheduleSlot(label = "", daysMask = 0, startMinute = 0, endMinute = 0))
                            .copy(label = label, daysMask = daysMask, startMinute = start, endMinute = end),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(if (initial == null) "Add class" else "Edit class") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Label") })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DAY_LABELS.forEachIndexed { i, name ->
                        val selected = (daysMask shr i) and 1 == 1
                        FilterChip(
                            selected = selected,
                            onClick = { daysMask = daysMask xor (1 shl i) },
                            label = { Text(name) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickTime(start) { start = it } }) { Text("Start ${minuteToText(start)}") }
                    OutlinedButton(onClick = { pickTime(end) { end = it } }) { Text("End ${minuteToText(end)}") }
                }
            }
        },
    )
}

@Composable
private fun RecordingsScreen(vm: MainViewModel, modifier: Modifier) {
    val recordings by vm.recordings.collectAsStateValue()
    val playingId by vm.nowPlayingId.collectAsStateValue()

    LazyColumn(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "Recordings are deleted after 30 days. Tap the star to keep one for good.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (recordings.isEmpty()) {
            item { Text("No recordings yet.") }
        }
        items(recordings, key = { it.id }) { rec ->
            RecordingRow(
                rec = rec,
                playing = playingId == rec.id,
                onPlay = { vm.togglePlayback(rec) },
                onKeep = { vm.toggleKeep(rec) },
                onDelete = { vm.deleteRecording(rec) },
            )
        }
    }
}

@Composable
private fun RecordingRow(
    rec: Recording,
    playing: Boolean,
    onPlay: () -> Unit,
    onKeep: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPlay) {
                Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = "Play")
            }
            Column(Modifier.weight(1f)) {
                Text(rec.title, fontWeight = FontWeight.Bold)
                Text("${formatDuration(rec.durationMs)} · ${formatSize(rec.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onKeep) {
                Icon(
                    if (rec.keepForever) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Keep",
                )
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete")
            }
        }
    }
}

@Composable
private fun DecoyHomeScreen(modifier: Modifier) {
    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Study Planner", style = MaterialTheme.typography.headlineSmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Welcome back", fontWeight = FontWeight.Bold)
                Text("Keep your class timetable here and plan your study week. Add your classes in the Schedule tab.")
            }
        }
        AssistantCard()
    }
}

// --- small formatting helpers ---

private fun minuteToText(min: Int): String {
    val h = min / 60
    val m = min % 60
    val ampm = if (h < 12) "AM" else "PM"
    val h12 = when {
        h == 0 -> 12
        h > 12 -> h - 12
        else -> h
    }
    return "%d:%02d %s".format(h12, m, ampm)
}

private fun daysText(mask: Int): String {
    val on = DAY_LABELS.filterIndexed { i, _ -> (mask shr i) and 1 == 1 }
    return if (on.isEmpty()) "No days" else on.joinToString(" ")
}

private val SKIP_DATE_FMT = DateTimeFormatter.ofPattern("EEE, d MMM yyyy")

private fun formatEpochDay(epochDay: Long): String =
    LocalDate.ofEpochDay(epochDay).format(SKIP_DATE_FMT)

private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "%d:%02d".format(m, s)
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1) "%.1f MB".format(mb) else "%.0f KB".format(bytes / 1024.0)
}
