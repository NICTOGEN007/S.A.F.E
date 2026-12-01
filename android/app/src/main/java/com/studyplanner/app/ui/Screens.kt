@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.studyplanner.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.material.icons.filled.Block
import com.studyplanner.app.focus.FocusStatus
import com.studyplanner.app.security.IntruderReport
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.studyplanner.app.cloud.CloudConfig
import com.studyplanner.app.cloud.CloudType
import com.studyplanner.app.data.Profile
import com.studyplanner.app.news.NewsTopic
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.recording.RecordingPlan
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class PermissionState(
    val mic: Boolean,
    val notifications: Boolean,
    val exactAlarm: Boolean,
    val batteryUnrestricted: Boolean = true,
)

// Six tabs; the rarely-used ones (recordings, vault, phone controls, settings) live under More.
private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Default.Home),
    Schedule("Schedule", Icons.Default.CalendarMonth),
    Todo("To-do", Icons.Default.Checklist),
    News("News", Icons.Default.Newspaper),
    Ask("Ask", Icons.Default.QuestionAnswer),
    More("More", Icons.Default.MoreHoriz),
}

private enum class MoreDest { Recordings, Vault, Focus, Controls, Settings }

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
    // The decoy is a plain study planner — no recordings tab, no recorder. Its News tab is the same public news.
    val tabs = if (decoy) listOf(Tab.Home, Tab.Schedule, Tab.News) else Tab.entries.toList()

    var tab by remember { mutableStateOf(Tab.Home) }
    if (tab !in tabs) tab = Tab.Home
    // A scanned pairing code is confirmed on the Ask tab, so go there once the real profile is open.
    val pairing by vm.pairing.collectAsStateValue()
    LaunchedEffect(pairing, decoy) { if (pairing != null && !decoy) tab = Tab.Ask }
    var moreDest by remember { mutableStateOf<MoreDest?>(null) }
    BackHandler(enabled = tab == Tab.More && moreDest != null) { moreDest = null }

    // Phone controls > Shake to lock: a shake while the app is open locks it (in either profile).
    val controls by vm.phoneControls.collectAsStateValue()
    ShakeToLockEffect(controls.shakeLock, controls.shakeSensitivity) { vm.lock() }

    // The vault camera takes the whole screen, bottom bar included. Its photos go only to the vault, so real profile only.
    var cameraOpen by remember { mutableStateOf(false) }
    if (cameraOpen && !decoy) {
        CameraScreen(onClose = { cameraOpen = false })
        return
    }

    // The keyboard needs the room while typing a question, so the bar steps aside.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0 && tab == Tab.Ask

    // The Ask tab takes the desktop app's dark orb look, bottom bar included.
    OrbTheme(on = tab == Tab.Ask) { Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            if (!typing) BentoNav(tabs, tab) { t ->
                if (t == Tab.More) moreDest = null
                tab = t
            }
        },
    ) { inner ->
        val content = Modifier.padding(inner).fillMaxSize()
        when (tab) {
            Tab.Home ->
                if (decoy) DecoyHomeScreen(content)
                else HomeScreen(
                    vm, permissions, onRequestPermissions, onOpenExactAlarmSettings, onRequestBatteryExemption,
                    onOpenAsk = { tab = Tab.Ask },
                    onOpenTodo = { tab = Tab.Todo },
                    onOpenNews = { tab = Tab.News },
                    onOpenVault = { moreDest = MoreDest.Vault; tab = Tab.More },
                    modifier = content,
                )
            Tab.Schedule -> ScheduleScreen(vm, content)
            Tab.Todo -> TodoScreen(vm, content)
            Tab.News -> NewsScreen(vm, content)
            Tab.Ask -> AskScreen(vm, permissions.mic, onRequestPermissions, content)
            Tab.More -> MoreScreen(vm, permissions.mic, moreDest, { moreDest = it }, { cameraOpen = true }, content)
        }
    } }
}

/** The floating bottom bar: icons only, the current tab sits in a lemon pill. */
@Composable
private fun BentoNav(tabs: List<Tab>, selected: Tab, onSelect: (Tab) -> Unit) {
    GlassBar(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Row(
            Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEach { t ->
                val on = t == selected
                Box(
                    Modifier
                        .weight(if (on) 1.5f else 1f)
                        .height(46.dp)
                        .clip(CircleShape)
                        .background(if (on) Bento.Lemon else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(t) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(t.icon, contentDescription = t.label, tint = if (on) Bento.Ink else Bento.BarIdle)
                }
            }
        }
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val TODAY_FORMAT = DateTimeFormatter.ofPattern("EEE d MMM")

/** The big next-class time: `9:00` large with `AM` beside it. */
@Composable
private fun BigTime(millis: Long) {
    val parts = clockText(millis).split(' ', limit = 2)
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(vertical = 2.dp)) {
        Text(parts[0], fontSize = 60.sp, lineHeight = 60.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-3).sp)
        if (parts.size > 1) {
            Text(parts[1], Modifier.padding(start = 6.dp, bottom = 8.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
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
    onOpenTodo: () -> Unit,
    onOpenNews: () -> Unit,
    onOpenVault: () -> Unit,
    modifier: Modifier,
) {
    val armed by vm.armed.collectAsStateValue()
    val status by vm.recorderStatus.collectAsStateValue()
    val slots by vm.slots.collectAsStateValue()
    val skipDates by vm.skipDates.collectAsStateValue()
    val tasks by vm.todos.collectAsStateValue()
    val news by vm.news.collectAsStateValue()
    val vaultItems by vm.vaultItems.collectAsStateValue()
    val intruders by vm.intruderReport.collectAsStateValue()
    val newsTopics by vm.newsTopics.collectAsStateValue()
    val topStory = remember(news, newsTopics) { briefOf(news, newsTopics).firstOrNull() }
    val ui by vm.assistant.ui.collectAsStateValue()
    val now by rememberNow()
    val ready = permissions.mic && permissions.notifications

    val skip = remember(skipDates) { skipDates.map { it.epochDay }.toSet() }
    val activeNow = remember(slots, skip, now) { RecordingPlan.activeAt(slots, skip, now) }
    val next = remember(slots, skip, now) { RecordingPlan.nextStart(slots, skip, now) }
    val missed = armed && activeNow != null && !status.recording

    val today = remember(now) { LocalDate.now() }
    val dow = today.dayOfWeek.value - 1
    val classesToday = if (today.toEpochDay() in skip) 0 else slots.count { it.enabled && (it.daysMask shr dow) and 1 == 1 }
    val dueToday = tasks.count {
        !isDoneNow(it, today.toEpochDay()) &&
            if (it.repeating) (it.daysMask shr dow) and 1 == 1 else it.dateEpochDay <= today.toEpochDay()
    }
    val open = tasks.count { !isDoneNow(it, today.toEpochDay()) }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoHeader("S.A.F.E", today.format(TODAY_FORMAT))

        intruders?.let { r -> IntruderTile(r, onOpenVault = onOpenVault, onDismiss = { vm.dismissIntruderReport() }) }


        BentoTile(Modifier.fillMaxWidth(), Bento.Blue) {
            when {
                status.recording -> {
                    TileLabel("Recording now")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PulsingDot(Bento.Lemon)
                        Text("Recording", fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.5).sp)
                    }
                    Text(status.label ?: "Class", style = MaterialTheme.typography.titleLarge)
                    TileNote("since ${status.since?.let { clockText(it) } ?: "—"}")
                }
                missed -> {
                    TileLabel("Class in progress")
                    Text("Not recording", fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.2).sp)
                    TileNote("${activeNow?.slot?.label?.ifBlank { "Class" }} is on but it isn't recording yet.")
                    Button(
                        onClick = { vm.resumeTimetable() }, enabled = ready,
                        modifier = Modifier.padding(top = 8.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = Bento.Lemon, contentColor = Bento.Ink,
                            disabledContainerColor = Color.White.copy(alpha = 0.2f), disabledContentColor = Color.White.copy(alpha = 0.5f),
                        ),
                    ) { Text("Start recording") }
                }
                armed && next != null -> {
                    val until = next.second - now
                    TileLabel(if (until < 12 * 3_600_000L) "Next class · in ${formatDuration(until)}" else "Next class")
                    BigTime(next.second)
                    Text(next.first.label.ifBlank { "Class" }, style = MaterialTheme.typography.titleLarge)
                    TileNote("${whenText(next.second, now).substringBefore(",")} · until ${minuteToText(next.first.endMinute)}")
                }
                armed -> {
                    TileLabel("Timetable")
                    Text("Timetable is on", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
                    TileNote("Add a class in Schedule and it will record automatically. Until then nothing runs in the background.")
                }
                else -> {
                    TileLabel("Timetable")
                    Text("Timetable is off", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
                    TileNote("Turn it on below to record your classes.")
                }
            }
        }

        if (!ready) {
            BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
                Text("Permissions needed", style = MaterialTheme.typography.titleMedium)
                if (!permissions.mic) Text("• Microphone")
                if (!permissions.notifications) Text("• Notifications")
                Button(onClick = onRequestPermissions, colors = inkButtonColors(), modifier = Modifier.padding(top = 6.dp)) { Text("Grant") }
            }
        }
        if (!permissions.exactAlarm) {
            BentoTile(Modifier.fillMaxWidth(), Bento.Lemon) {
                Text("Exact alarms off", style = MaterialTheme.typography.titleMedium)
                TileNote("Needed to start recordings exactly on time.")
                Button(onClick = onOpenExactAlarmSettings, colors = inkButtonColors(), modifier = Modifier.padding(top = 6.dp)) { Text("Open settings") }
            }
        }
        if (!permissions.batteryUnrestricted) {
            BentoTile(Modifier.fillMaxWidth(), Bento.Lemon) {
                Text("Keep recording in the background", style = MaterialTheme.typography.titleMedium)
                TileNote(
                    "Samsung's battery manager can stop the app overnight, which is the most common reason " +
                        "a scheduled class doesn't record. Allow it to run unrestricted.",
                )
                Button(onClick = onRequestBatteryExemption, colors = inkButtonColors(), modifier = Modifier.padding(top = 6.dp)) { Text("Allow") }
            }
        }

        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BentoTile(Modifier.weight(1f).fillMaxHeight(), Bento.Lemon) {
                TileLabel("Timetable")
                Text(if (armed) "Armed" else "Off", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                TileNote(if (classesToday == 1) "1 class today" else "$classesToday classes today")
                Box(Modifier.weight(1f))
                Switch(
                    checked = armed, enabled = ready, onCheckedChange = { vm.setArmed(it) },
                    colors = inkSwitchColors(), modifier = Modifier.padding(top = 8.dp),
                )
            }
            val canTest = ready && !status.recording
            BentoTile(
                Modifier.weight(1f).fillMaxHeight().dimmed(!canTest), Bento.Coral,
                onClick = if (canTest) ({ vm.recordTestClip() }) else null,
            ) {
                TileLabel("Quick test")
                Text("Record 10 sec", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                Box(Modifier.weight(1f))
                InkDisc(Icons.Default.Mic, Bento.Coral, Modifier.padding(top = 8.dp))
            }
        }

        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BentoTile(Modifier.weight(1f).fillMaxHeight(), Bento.Mint, onClick = onOpenTodo) {
                TileLabel("To-do")
                Text(if (dueToday == 0) "All clear" else "$dueToday due today", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                TileNote("$open open")
            }
            BentoTile(Modifier.weight(1f).fillMaxHeight(), Bento.Sky, onClick = onOpenVault) {
                TileLabel("Vault")
                Text(
                    when (vaultItems.size) { 0 -> "Empty"; 1 -> "1 file"; else -> "${vaultItems.size} files" },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold,
                )
                TileNote("Encrypted")
            }
        }

        if (topStory != null) {
            GlassCard(Modifier.fillMaxWidth(), onClick = onOpenNews) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    TileLabel("Top story")
                    Text(
                        topStory.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    TileNote(storyMeta(topStory, now))
                }
            }
        }

        BentoTile(Modifier.fillMaxWidth(), Bento.Lilac, onClick = onOpenAsk) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    TileLabel("Assistant")
                    Text("Ask S.A.F.E", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    TileNote(assistantStatus(ui.link, ui.config.isSet) + " · tap to ask")
                }
                InkDisc(Icons.Default.Mic, Bento.Lilac)
            }
        }
    }
}

/** Someone typed wrong passwords while the app was locked. Shown until dismissed, in the real profile only. */
@Composable
private fun IntruderTile(report: IntruderReport, onOpenVault: () -> Unit, onDismiss: () -> Unit) {
    BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
        TileLabel("While you were away")
        Text(
            if (report.attempts == 1) "1 wrong password" else "${report.attempts} wrong passwords",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold,
        )
        TileNote(
            (if (report.attempts == 1) "At ${whenText(report.lastAt, System.currentTimeMillis())}."
            else "From ${whenText(report.firstAt, System.currentTimeMillis())} to ${clockText(report.lastAt)}.") +
                when (report.photos) {
                    0 -> " No photo was taken."
                    1 -> " 1 photo of whoever typed it is in the vault."
                    else -> " ${report.photos} photos of whoever typed them are in the vault."
                },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            if (report.photos > 0) Button(onClick = onOpenVault, colors = inkButtonColors()) { Text("See photos") }
            TextButton(onClick = onDismiss) { Text("Dismiss", color = Bento.Ink) }
        }
    }
}

@Composable
internal fun PulsingDot(color: Color = MaterialTheme.colorScheme.primary) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val a by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Box(Modifier.size(14.dp).alpha(a).background(color, CircleShape))
}

@Composable
private fun DecoyHomeScreen(modifier: Modifier) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoHeader("Study planner", LocalDate.now().format(TODAY_FORMAT))
        BentoTile(Modifier.fillMaxWidth(), Bento.Blue) {
            Text("Welcome back", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
            TileNote("Keep your class timetable here and plan your study week. Add your classes in the Schedule tab.")
        }
    }
}

/** The tab for everything you don't open every day. */
@Composable
private fun MoreScreen(
    vm: MainViewModel,
    micGranted: Boolean,
    dest: MoreDest?,
    onDest: (MoreDest?) -> Unit,
    onOpenCamera: () -> Unit,
    modifier: Modifier,
) {
    if (dest == null) {
        val recordings by vm.recordings.collectAsStateValue()
        val vaultItems by vm.vaultItems.collectAsStateValue()
        val controls by vm.phoneControls.collectAsStateValue()
        val focus by vm.focusStatus.collectAsStateValue()
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BentoHeader("More")
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoTile(Modifier.weight(1f).fillMaxHeight(), Bento.Coral, onClick = { onDest(MoreDest.Recordings) }) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Box(Modifier.weight(1f).padding(bottom = 18.dp))
                    Text("Recordings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    TileNote(if (recordings.size == 1) "1 clip" else "${recordings.size} clips")
                }
                BentoTile(Modifier.weight(1f).fillMaxHeight(), Bento.Sky, onClick = { onDest(MoreDest.Vault) }) {
                    Icon(Icons.Default.Folder, contentDescription = null)
                    Box(Modifier.weight(1f).padding(bottom = 18.dp))
                    Text("Vault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    TileNote(if (vaultItems.size == 1) "1 file" else "${vaultItems.size} files")
                }
            }
            BentoTile(Modifier.fillMaxWidth(), Bento.Blue, onClick = onOpenCamera) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Camera", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        TileNote("Photos and videos go straight into the vault, never the gallery")
                    }
                    Icon(Icons.Default.PhotoCamera, contentDescription = null)
                }
            }
            BentoTile(Modifier.fillMaxWidth(), Bento.Lilac, onClick = { onDest(MoreDest.Focus) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Focus", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        TileNote(
                            when (val f = focus) {
                                FocusStatus.NotSetUp -> "Ban Instagram and games for good"
                                is FocusStatus.Active ->
                                    if (f.lifted) "Blocks lifted · enter a number to block again" else "${f.banned} banned · ${f.blocked} blocked"
                            },
                        )
                    }
                    Icon(Icons.Default.Block, contentDescription = null)
                }
            }
            BentoTile(Modifier.fillMaxWidth(), Bento.Mint, onClick = { onDest(MoreDest.Controls) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Phone controls", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        TileNote(if (controls.shakeTorch) "Shake for flashlight is on" else "Shake for flashlight")
                    }
                    Icon(Icons.Default.Tune, contentDescription = null)
                }
            }
            BentoTile(Modifier.fillMaxWidth(), Bento.Lemon, onClick = { onDest(MoreDest.Settings) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        TileNote("Quality, cloud backup, security")
                    }
                    Icon(Icons.Default.Settings, contentDescription = null)
                }
            }
        }
    } else {
        Column(modifier) {
            Row(
                Modifier.padding(start = 14.dp, top = 10.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(role = Role.Button) { onDest(null) }
                    .padding(start = 10.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("More", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.weight(1f)) {
                val inner = Modifier.fillMaxSize()
                when (dest) {
                    MoreDest.Recordings -> RecordingsScreen(vm, micGranted, inner)
                    MoreDest.Vault -> VaultScreen(vm, onOpenCamera, inner)
                    MoreDest.Focus -> FocusScreen(vm, inner)
                    MoreDest.Controls -> PhoneControlsScreen(vm, inner)
                    MoreDest.Settings -> SettingsScreen(vm, inner)
                }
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

        NewsSettings(vm)

        // The decoy never shows, or can switch on, the model: it is only offered in the real profile.
        val profile by vm.activeProfile.collectAsStateValue()
        if (profile == Profile.REAL) OnPhoneAiSettings(vm)

        CloudSection(vm)

        DiagnosticsCard()

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Security", fontWeight = FontWeight.Bold)
                IntruderPhotoSetting(vm)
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

/** Settings > Security > Intruder photo. Turning it on asks for the camera if it isn't allowed yet. */
@Composable
private fun IntruderPhotoSetting(vm: MainViewModel) {
    val context = LocalContext.current
    val on by vm.intruderPhotoOn.collectAsStateValue()
    fun cameraAllowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var camera by remember { mutableStateOf(cameraAllowed()) }
    LifecycleResumeEffect(Unit) { camera = cameraAllowed(); onPauseOrDispose {} }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.cancelPickerTrip()
        camera = ok
        if (ok) vm.setIntruderPhoto(true)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Intruder photo", fontWeight = FontWeight.Medium)
            Text(
                "On every wrong password, the front camera quietly takes a photo and saves it to the vault. " +
                    "Home tells you after you unlock. Android shows its green camera dot for a moment.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (on && !camera) {
                Text(
                    "The camera isn't allowed, so wrong passwords are only counted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Switch(
            checked = on && camera,
            onCheckedChange = { want ->
                when {
                    !want -> vm.setIntruderPhoto(false)
                    camera -> vm.setIntruderPhoto(true)
                    else -> {
                        vm.expectPickerTrip() // the permission dialog mustn't lock the app
                        ask.launch(Manifest.permission.CAMERA)
                    }
                }
            },
        )
    }
}

@Composable
private fun NewsSettings(vm: MainViewModel) {
    val topics by vm.newsTopics.collectAsStateValue()
    val refreshing by vm.newsRefreshing.collectAsStateValue()
    val updatedAt by vm.newsUpdatedAt.collectAsStateValue()
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("News topics", fontWeight = FontWeight.Bold)
            Text(
                "The News tab shows only the topics switched on. Fewer topics means a shorter brief and less data used.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NewsTopic.entries.forEach { topic ->
                val on = topic in topics
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(12.dp).background(topicColor(topic), CircleShape))
                    Text(topic.label, Modifier.weight(1f))
                    // The last topic left on can't be switched off: the tab would have nothing to show.
                    Switch(checked = on, enabled = !(on && topics.size == 1), onCheckedChange = { vm.setNewsTopic(topic, it) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.refreshNews(force = true) }, enabled = !refreshing) {
                    Text(if (refreshing) "Refreshing…" else "Refresh now")
                }
                if (updatedAt > 0) {
                    Text(
                        "Updated ${agoText(updatedAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
