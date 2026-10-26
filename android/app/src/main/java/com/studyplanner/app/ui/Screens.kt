@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.studyplanner.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.studyplanner.app.cloud.CloudConfig
import com.studyplanner.app.cloud.CloudType
import com.studyplanner.app.data.Profile
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.recording.RecordingPlan

data class PermissionState(
    val mic: Boolean,
    val notifications: Boolean,
    val exactAlarm: Boolean,
    val batteryUnrestricted: Boolean = true,
)

// Seven tabs: only the selected one shows its name, so they all fit.
private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Default.Home),
    Schedule("Schedule", Icons.Default.CalendarMonth),
    Todo("To-do", Icons.Default.Checklist),
    Ask("Ask", Icons.Default.QuestionAnswer),
    Recordings("Audio", Icons.Default.Mic), // the screen itself is titled "Recordings"
    Vault("Vault", Icons.Default.Folder),
    Settings("Settings", Icons.Default.Settings),
}

@Composable
fun AppScreen(
    vm: MainViewModel,
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
) {
    val profile by vm.activeProfile.collectAsStateValue()
    val decoy = profile == Profile.DECOY
    // The decoy is a plain study planner — no recordings tab, no recorder.
    val tabs = if (decoy) listOf(Tab.Home, Tab.Schedule) else Tab.entries.toList()

    var tab by remember { mutableStateOf(Tab.Home) }
    if (tab !in tabs) tab = Tab.Home

    // The keyboard needs the room while typing a question, so the bar steps aside.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0 && tab == Tab.Ask

    // The Ask tab takes the desktop app's dark orb look, bottom bar included.
    OrbTheme(on = tab == Tab.Ask) { Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            if (!typing) GlassBar(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                NavigationBar(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    containerColor = Color.Transparent,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    tabs.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, contentDescription = t.label) },
                            alwaysShowLabel = false,
                            label = { Text(t.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                            colors = NavigationBarItemDefaults.colors(
                                // No pill: seven tabs leave each one narrower than the indicator, which got clipped.
                                indicatorColor = Color.Transparent,
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { inner ->
        val content = Modifier.padding(inner).fillMaxSize()
        when (tab) {
            Tab.Home ->
                if (decoy) DecoyHomeScreen(content)
                else HomeScreen(
                    vm, permissions, onRequestPermissions, onOpenExactAlarmSettings, onRequestBatteryExemption,
                    onOpenAsk = { tab = Tab.Ask }, modifier = content,
                )
            Tab.Schedule -> ScheduleScreen(vm, content)
            Tab.Todo -> TodoScreen(vm, content)
            Tab.Ask -> AskScreen(vm, permissions.mic, onRequestPermissions, content)
            Tab.Recordings -> RecordingsScreen(vm, permissions.mic, content)
            Tab.Vault -> VaultScreen(vm, content)
            Tab.Settings -> SettingsScreen(vm, content)
        }
    } }
}

/** App title for the top of a screen: owl badge plus the stamped wordmark. */
@Composable
fun SafeHeader() {
    Row(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        OwlBadge(size = 52.dp)
        SafeWordmark(tile = 40.dp)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HomeScreen(
    vm: MainViewModel,
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenAsk: () -> Unit,
    modifier: Modifier,
) {
    val armed by vm.armed.collectAsStateValue()
    val status by vm.recorderStatus.collectAsStateValue()
    val slots by vm.slots.collectAsStateValue()
    val skipDates by vm.skipDates.collectAsStateValue()
    val now by rememberNow()
    val ready = permissions.mic && permissions.notifications

    val skip = remember(skipDates) { skipDates.map { it.epochDay }.toSet() }
    val activeNow = remember(slots, skip, now) { RecordingPlan.activeAt(slots, skip, now) }
    val next = remember(slots, skip, now) { RecordingPlan.nextStart(slots, skip, now) }
    val missed = armed && activeNow != null && !status.recording

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SafeHeader()

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    status.recording -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PulsingDot()
                            Text("Recording now", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            "${status.label ?: "Class"} · since ${status.since?.let { clockText(it) } ?: "—"}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    missed -> {
                        Text("Class in progress", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${activeNow?.slot?.label?.ifBlank { "Class" }} is on but it isn't recording yet.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { vm.resumeTimetable() }, enabled = ready) { Text("Start recording") }
                    }
                    armed && next != null -> {
                        Text("Next class", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(
                            next.first.label.ifBlank { "Class" },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(whenText(next.second, now), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    armed -> {
                        Text("Timetable is on", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Add a class in Schedule and it will record automatically.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> {
                        Text("Timetable is off", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Turn it on below to record your classes.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (!ready) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Permissions needed", fontWeight = FontWeight.Bold)
                    if (!permissions.mic) Text("• Microphone")
                    if (!permissions.notifications) Text("• Notifications")
                    Button(onClick = onRequestPermissions) { Text("Grant") }
                }
            }
        }
        if (!permissions.exactAlarm) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Exact alarms off", fontWeight = FontWeight.Bold)
                    Text("Needed to start recordings exactly on time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onOpenExactAlarmSettings) { Text("Open settings") }
                }
            }
        }

        if (!permissions.batteryUnrestricted) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Keep recording in the background", fontWeight = FontWeight.Bold)
                    Text(
                        "Samsung's battery manager can stop the app overnight, which is the most common reason " +
                            "a scheduled class doesn't record. Allow it to run unrestricted.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onRequestBatteryExemption) { Text("Allow") }
                }
            }
        }

        GlassCard(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Timetable", fontWeight = FontWeight.Bold)
                    Text(
                        if (armed) "On — records your classes on schedule" else "Off",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = armed, enabled = ready, onCheckedChange = { vm.setArmed(it) })
            }
        }

        OutlinedButton(onClick = { vm.recordTestClip() }, enabled = ready && !status.recording) {
            Text("Record 10-second test")
        }

        AssistantCard(vm, onOpenAsk)
    }
}

@Composable
internal fun PulsingDot() {
    val transition = rememberInfiniteTransition(label = "pulse")
    val a by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Box(Modifier.size(12.dp).alpha(a).background(MaterialTheme.colorScheme.primary, CircleShape))
}

@Composable
private fun DecoyHomeScreen(modifier: Modifier) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SafeHeader()
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Welcome back", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "Keep your class timetable here and plan your study week. Add your classes in the Schedule tab.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AssistantCard(vm: MainViewModel, onOpen: () -> Unit) {
    val ui by vm.assistant.ui.collectAsStateValue()
    GlassCard(Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(Icons.Default.SmartToy, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
            Column {
                Text("AI assistant", fontWeight = FontWeight.Bold)
                Text(
                    assistantStatus(ui.link, ui.config.isSet) + " · tap to ask",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsScreen(vm: MainViewModel, modifier: Modifier) {
    val bitrate by vm.bitrate.collectAsStateValue()
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenTitle("Settings")

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Recording quality", fontWeight = FontWeight.Bold)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(64, 96, 128).forEachIndexed { i, kbps ->
                        SegmentedButton(
                            selected = bitrate == kbps,
                            onClick = { vm.setBitrate(kbps) },
                            shape = SegmentedButtonDefaults.itemShape(i, 3),
                        ) { Text("$kbps kbps") }
                    }
                }
                Text(
                    "Higher is clearer but larger. 128 kbps ≈ 58 MB per hour.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        CloudSection(vm)

        DiagnosticsCard()

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Security", fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { vm.lock() }) { Text("Lock now") }
                Text(
                    "The app also locks automatically whenever it goes to the background.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Cloud backup (WebDAV)", fontWeight = FontWeight.Bold)
                    Text(
                        "Nextcloud, a NAS, or your own server. Files are encrypted before upload and filed by date.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = { enabled = it; status = null })
            }
            if (enabled && loaded) {
                GlassField(url, { url = it; status = null }, "Server URL (folder)", Modifier.fillMaxWidth())
                GlassField(user, { user = it; status = null }, "Username", Modifier.fillMaxWidth())
                GlassField(pass, { pass = it; status = null }, "Password", Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Switch(checked = mobile, onCheckedChange = { mobile = it })
                    Text("Upload on mobile data")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        status = "Testing…"
                        vm.testCloud(current()) { ok -> status = if (ok) "Connected ✓" else "Couldn't connect" }
                    }) { Text("Test") }
                    Button(onClick = { vm.saveCloudConfig(current()) { status = "Saved" } }) { Text("Save") }
                }
            }
            if (!enabled && loaded) {
                Button(onClick = { vm.saveCloudConfig(current()) { status = "Saved" } }) { Text("Save") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** What the timetable has been doing, so a missed recording can be explained from the phone. */
@Composable
private fun DiagnosticsCard() {
    val context = LocalContext.current
    var lines by remember { mutableStateOf(EventLog.read(context)) }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Recording log", fontWeight = FontWeight.Bold)
            Text(
                "Newest first. If a class didn't record, the reason is usually here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { lines = EventLog.read(context) }) { Text("Refresh") }
                OutlinedButton(onClick = { EventLog.clear(context); lines = emptyList() }) { Text("Clear") }
            }
            if (lines.isEmpty()) {
                Text("Nothing logged yet.", style = MaterialTheme.typography.bodySmall)
            } else {
                lines.take(25).forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
            }
        }
    }
}
