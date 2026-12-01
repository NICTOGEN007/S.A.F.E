package com.studyplanner.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.studyplanner.app.ai.AssistantClient
import com.studyplanner.app.ai.Link
import com.studyplanner.app.ai.Phase
import com.studyplanner.app.ai.local.ParsedReminder
import com.studyplanner.app.data.ChatMessage
import com.studyplanner.app.data.TodoTask
import kotlinx.coroutines.delay

// The desktop app's palette (ui/qml/Main.qml), so the Ask tab looks the same on the phone.
private val Night = Color(0xFF07080C)
private val Ink = Color(0xFFC9D1E6)
private val Dim = Color(0xFF6D7791)
private val Panel = Color(0xFF11141D)
private val Raised = Color(0xFF151A26)
private val Edge = Color(0xFF232A3A)
private val Cyan = Color(0xFF12B8E8)
private val Violet = Color(0xFF8A45F0)
private val Amber = Color(0xFFFF9D3D)
private val Green = Color(0xFF3DDC97)
private val Red = Color(0xFFE5484D)

private val OrbScheme = darkColorScheme(
    primary = Cyan,
    onPrimary = Night,
    secondary = Amber,
    background = Night,
    onBackground = Ink,
    surface = Panel,
    onSurface = Ink,
    surfaceVariant = Raised,
    onSurfaceVariant = Dim,
    outline = Edge,
    outlineVariant = Edge,
    error = Red,
)

/**
 * The dark, orb-lit look of the desktop app, for the Ask tab only. Covers the whole screen (the bottom bar
 * too) while [on], and turns the system bar icons light so they stay readable over it.
 */
@Composable
fun OrbTheme(on: Boolean, content: @Composable () -> Unit) {
    val scheme = if (on) OrbScheme else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
            Box(Modifier.fillMaxSize().then(if (on) Modifier.background(Night) else Modifier)) { content() }
        }
    }
    val window = LocalContext.current.findActivity()?.window
    DisposableEffect(on, window) {
        if (on && window != null) {
            val controls = WindowCompat.getInsetsController(window, window.decorView)
            val statusWasLight = controls.isAppearanceLightStatusBars
            val navWasLight = controls.isAppearanceLightNavigationBars
            controls.isAppearanceLightStatusBars = false
            controls.isAppearanceLightNavigationBars = false
            onDispose {
                controls.isAppearanceLightStatusBars = statusWasLight
                controls.isAppearanceLightNavigationBars = navWasLight
            }
        } else {
            onDispose { }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Talk to the assistant that runs on your own PC: the orb, a Talk button, the conversation and a box to type
 * in, as in the desktop app. Speak (the answer is spoken back) or type (spoken only when Voice is on).
 * Everything goes to the server you set up, over an encrypted connection, and nowhere else.
 */
@Composable
fun AskScreen(vm: MainViewModel, micAllowed: Boolean, onRequestMic: () -> Unit, modifier: Modifier) {
    val ui by vm.assistant.ui.collectAsStateValue()
    val messages by vm.chat.collectAsStateValue()
    var showServer by remember { mutableStateOf(false) }
    var editReminder by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current

    // Offline, with the on-phone model on: typing works even when no server has been set up, and answers come from the phone.
    val onPhone = ui.localAsk && ui.link != Link.Connected
    val canAsk = ui.config.isSet || ui.localAsk
    val rows = messages.size + (if (ui.streaming.isNotEmpty()) 1 else 0) + (if (ui.pendingReminder != null) 1 else 0)
    LaunchedEffect(rows, ui.streaming.length / 40) {
        if (rows > 0) listState.animateScrollToItem(rows - 1)
    }
    LaunchedEffect(ui.notice) {
        if (ui.notice != null) {
            delay(7_000)
            vm.assistant.clearNotice()
        }
    }

    val failed = ui.link as? Link.Failed
    val mode = when {
        failed != null && ui.config.isSet && !ui.localAsk -> OrbMode.Error
        ui.phase == Phase.Listening -> OrbMode.Listening
        ui.phase == Phase.Thinking -> OrbMode.Thinking
        ui.phase == Phase.Speaking -> OrbMode.Speaking
        else -> OrbMode.Idle
    }

    Column(
        modifier.imePadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("S.A.F.E", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
            Box(Modifier.weight(1f))
            Box(
                Modifier.padding(end = 6.dp).size(10.dp).background(
                    when (ui.link) {
                        Link.Connected -> Green
                        Link.Connecting -> Amber
                        else -> Red
                    },
                    CircleShape,
                ),
            )
            if (messages.isNotEmpty()) {
                IconButton(onClick = { vm.assistant.clearChat() }) { Icon(Icons.Default.DeleteSweep, contentDescription = "Clear conversation", tint = Ink) }
            }
            IconButton(onClick = { showServer = true }) { Icon(Icons.Default.Settings, contentDescription = "Server settings", tint = Ink) }
        }

        if (failed != null && ui.config.isSet && ui.localAsk) {
            Banner("Your PC can't be reached, so answers come from the model on this phone.", isError = false) {
                IconButton(onClick = { vm.assistant.retry() }) { Icon(Icons.Default.Refresh, contentDescription = "Try your PC again", tint = Ink) }
            }
        } else if (failed != null && ui.config.isSet) {
            Banner(failed.reason, isError = true) {
                IconButton(onClick = { vm.assistant.retry() }) { Icon(Icons.Default.Refresh, contentDescription = "Try again", tint = Ink) }
            }
        } else if (ui.notice != null) {
            Banner(ui.notice!!, isError = false) {
                IconButton(onClick = { vm.assistant.clearNotice() }) { Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = Ink) }
            }
        }

        // The orb is drawn square and centred. Its glow, ripples and sparks reach well past the sphere, so the
        // square may be larger than the room left; everything near its edge has faded to nothing.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = maxOf(maxHeight, minOf(maxWidth, maxHeight * 1.7f))
            Orb(mode, ui.level, Modifier.requiredSize(side))
        }

        TalkButton(
            label = when (ui.phase) {
                Phase.Idle -> if (onPhone) "Offline: type below" else "Talk"
                Phase.Listening -> "Send"
                Phase.Thinking -> "Cancel"
                Phase.Speaking -> "Interrupt"
            },
            color = when (ui.phase) {
                Phase.Thinking -> Violet
                Phase.Speaking -> Amber
                else -> Cyan
            },
            // Voice goes to the PC; on the phone's own model there is nothing to talk to, only to type to.
            enabled = if (onPhone) ui.phase == Phase.Thinking || ui.phase == Phase.Speaking else ui.config.isSet,
        ) {
            focus.clearFocus() // put the keyboard away while talking
            when (ui.phase) {
                Phase.Idle, Phase.Listening -> if (micAllowed) vm.assistant.toggleMic(true) else onRequestMic()
                Phase.Thinking, Phase.Speaking -> vm.assistant.interrupt()
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .weight(0.8f) // shares the room with the orb, so the keyboard squeezes both rather than push the input off
                .clip(RoundedCornerShape(12.dp))
                .background(Panel),
        ) {
            when {
                !canAsk -> Column(
                    Modifier.align(Alignment.Center).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Link this phone to the assistant running on your own computer.",
                        color = Dim, fontSize = 14.sp, textAlign = TextAlign.Center,
                    )
                    Button(onClick = { showServer = true }) { Text("Set up server") }
                }
                messages.isEmpty() && ui.streaming.isEmpty() && ui.pendingReminder == null -> Text(
                    if (onPhone) "Your PC isn't connected. Type a question and the model on this phone will answer."
                    else "Tap Talk and say something, or type below.",
                    Modifier.align(Alignment.Center).padding(16.dp),
                    color = Dim, fontSize = 14.sp, textAlign = TextAlign.Center,
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(messages, key = { it.id }) { Bubble(it.fromUser, it.text, it.onDevice) }
                    if (ui.streaming.isNotEmpty()) item(key = "streaming") { Bubble(false, ui.streaming + " …", onDevice = onPhone) }
                    ui.pendingReminder?.let { r ->
                        item(key = "reminder") {
                            ReminderCard(r, onAdd = { vm.addPendingReminder() }, onEdit = { editReminder = true }, onDismiss = { vm.assistant.dismissReminder() })
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val send = {
                if (draft.isNotBlank() && canAsk) {
                    vm.assistant.sendText(draft)
                    draft = ""
                }
            }
            TypeBox(draft, { draft = it }, onSend = send, modifier = Modifier.weight(1f))
            SquareButton(Raised, enabled = draft.isNotBlank() && canAsk, onClick = send) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = if (draft.isNotBlank()) Ink else Dim)
            }
            val voice = ui.config.speakReplies
            SquareButton(if (voice) Amber else Raised, onClick = { vm.assistant.setSpeakReplies(!voice) }) {
                Icon(
                    if (voice) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = if (voice) "Voice on: typed questions are answered aloud" else "Voice off: typed questions get a text answer",
                    tint = if (voice) Night else Ink,
                )
            }
        }
    }

    if (showServer) ServerDialog(vm, onDismiss = { showServer = false })
    val toEdit = ui.pendingReminder
    if (editReminder && toEdit != null) {
        // The same editor as the to-do list, minus its alarm switch: a reminder made here never sets an alarm.
        TaskEditorDialog(
            initial = TodoTask(title = toEdit.title, minuteOfDay = toEdit.minuteOfDay, daysMask = toEdit.daysMask, dateEpochDay = toEdit.dateEpochDay, alarm = false),
            onDismiss = { editReminder = false },
            onSave = { t ->
                editReminder = false
                vm.assistant.takePendingReminder()
                vm.addReminder(ParsedReminder(t.title.trim(), t.minuteOfDay, t.dateEpochDay, t.daysMask))
            },
            offerAlarm = false,
        )
    } else if (editReminder) editReminder = false
    PairingDialog(vm)
}

/** Shown after scanning the PC's pairing QR code: nothing is saved until the person agrees. */
@Composable
private fun PairingDialog(vm: MainViewModel) {
    val pairing by vm.pairing.collectAsStateValue()
    val scanned = pairing ?: return
    var error by remember(scanned) { mutableStateOf<String?>(null) }
    val host = scanned.address.substringAfter("://").substringBefore('/')
    AlertDialog(
        onDismissRequest = vm::dismissPairing,
        title = { Text("Pair with this server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(host, style = MaterialTheme.typography.titleSmall)
                Text(
                    "This will use it for your questions and replace any server you set up before. " +
                        "Only continue if you scanned the code on your own PC.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { Button(onClick = { error = vm.acceptPairing() }) { Text("Pair") } },
        dismissButton = { TextButton(onClick = vm::dismissPairing) { Text("Cancel") } },
    )
}

internal fun assistantStatus(link: Link, configured: Boolean): String = when {
    !configured -> "Not connected to a server yet"
    link == Link.Connected -> "Connected to your server"
    link == Link.Connecting -> "Connecting…"
    link is Link.Failed && link.reason == AssistantClient.REJECTED -> "Token refused"
    link is Link.Failed -> "Can't reach your server"
    else -> "Offline"
}

@Composable
private fun Banner(text: String, isError: Boolean, action: @Composable () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isError) Color(0xFF3A1A1F) else Color(0xFF1B2433))
            .border(BorderStroke(1.dp, if (isError) Color(0xFF7A2F38) else Color(0xFF2C3A52)), shape)
            .padding(start = 12.dp, top = 2.dp, bottom = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = Ink, fontSize = 14.sp)
        action()
    }
}

@Composable
private fun TalkButton(label: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Box(
        Modifier
            .size(width = 200.dp, height = 52.dp)
            .clip(shape)
            .background(if (enabled) color else Color(0xFF4A5164))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Night, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** [onDevice] marks an answer written by the model on this phone, so it is never mistaken for one from your PC. */
@Composable
private fun Bubble(mine: Boolean, text: String, onDevice: Boolean = false) {
    val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.74f).dp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier
                .widthIn(max = maxWidth)
                .clip(RoundedCornerShape(12.dp))
                .background(if (mine) Color(0xFF10303C) else Color(0xFF38210F))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text, color = if (mine) Color(0xFFD6F5FF) else Color(0xFFFFE8CC), fontSize = 15.sp)
            if (onDevice && !mine) Text("On phone", color = Amber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
        }
    }
}

/** What a "remind me..." offline became. Nothing is saved until Add (or Save in Edit) is tapped. */
@Composable
private fun ReminderCard(reminder: ParsedReminder, onAdd: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Raised).border(BorderStroke(1.dp, Cyan), shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("REMINDER", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
        Text(reminder.describe(), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text("Goes into your to-do list. No alarm.", color = Dim, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onAdd) { Text("Add") }
            OutlinedButton(onClick = onEdit) { Text("Edit") }
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun TypeBox(value: String, onChange: (String) -> Unit, onSend: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier
            .heightIn(min = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(Panel)
            .border(BorderStroke(1.dp, if (focused) Cyan else Edge), shape),
        textStyle = TextStyle(color = Ink, fontSize = 15.sp),
        cursorBrush = SolidColor(Cyan),
        maxLines = 4,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 12.dp, vertical = 13.dp)) {
                if (value.isEmpty()) Text("Type a question", color = Dim, fontSize = 15.sp)
                inner()
            }
        },
    )
}

@Composable
private fun SquareButton(fill: Color, enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(fill)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun ServerDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val ui by vm.assistant.ui.collectAsStateValue()
    var address by remember { mutableStateOf(ui.config.address) }
    var token by remember { mutableStateOf(ui.config.token) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Your server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Like yourname.duckdns.org. Run python -m tools.pair on your PC to see both values.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ui.config.isSet) {
                    Text(assistantStatus(ui.link, true), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                GlassField(
                    address, { address = it; error = null }, "Server address",
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                )
                GlassField(
                    token, { token = it; error = null }, "Token",
                    Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                error = vm.assistant.saveServer(address, token, ui.config.speakReplies)
                if (error == null) onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (ui.config.isSet) {
                    TextButton(onClick = { vm.assistant.forgetServer(); onDismiss() }) { Text("Forget") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
