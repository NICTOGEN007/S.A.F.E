package com.studyplanner.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.studyplanner.app.ai.AssistantClient
import com.studyplanner.app.ai.Link
import com.studyplanner.app.ai.Phase
import com.studyplanner.app.data.ChatMessage
import kotlinx.coroutines.delay

/**
 * Talk to the assistant that runs on your own PC. Speak (the answer is spoken back) or type (the answer
 * is text). Everything goes to the server you set up, over an encrypted connection, and nowhere else.
 */
@Composable
fun AskScreen(vm: MainViewModel, micAllowed: Boolean, onRequestMic: () -> Unit, modifier: Modifier) {
    val ui by vm.assistant.ui.collectAsStateValue()
    val messages by vm.chat.collectAsStateValue()
    var showServer by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current

    val rows = messages.size + (if (ui.streaming.isNotEmpty()) 1 else 0)
    LaunchedEffect(rows, ui.streaming.length / 40) {
        if (rows > 0) listState.animateScrollToItem(rows - 1)
    }
    LaunchedEffect(ui.notice) {
        if (ui.notice != null) {
            delay(7_000)
            vm.assistant.clearNotice()
        }
    }

    Column(modifier.imePadding().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ScreenTitle("Ask", assistantStatus(ui.link, ui.config.isSet)) }
            if (messages.isNotEmpty()) {
                IconButton(onClick = { vm.assistant.clearChat() }) { Icon(Icons.Default.DeleteSweep, contentDescription = "Clear conversation") }
            }
            IconButton(onClick = { showServer = true }) { Icon(Icons.Default.Settings, contentDescription = "Server settings") }
        }

        val failed = ui.link as? Link.Failed
        if (failed != null && ui.config.isSet) {
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(failed.reason, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { vm.assistant.retry() }) { Icon(Icons.Default.Refresh, contentDescription = "Try again") }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !ui.config.isSet -> SetupPrompt { showServer = true }
                messages.isEmpty() && ui.streaming.isEmpty() ->
                    Text(
                        "Ask me anything. Type below, or tap the microphone and talk.",
                        Modifier.align(Alignment.Center).padding(32.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages, key = { it.id }) { Bubble(it) }
                    if (ui.streaming.isNotEmpty()) item(key = "streaming") { Bubble(ChatMessage(fromUser = false, text = ui.streaming + " ▍", createdAt = 0)) }
                    item(key = "end") { Spacer(Modifier.height(4.dp)) }
                }
            }
        }

        PhaseLine(ui.phase, ui.level, ui.notice) { vm.assistant.clearNotice() }

        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassField(
                value = draft,
                onValueChange = { draft = it },
                label = "Type a message",
                modifier = Modifier.weight(1f),
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (draft.isNotBlank()) { vm.assistant.sendText(draft); draft = "" } }),
            )
            val busy = ui.phase == Phase.Thinking || ui.phase == Phase.Speaking
            when {
                draft.isNotBlank() -> RoundButton(Icons.AutoMirrored.Filled.Send, "Send", enabled = ui.config.isSet) {
                    vm.assistant.sendText(draft)
                    draft = ""
                }
                busy -> RoundButton(Icons.Default.Stop, "Stop", hot = true) { vm.assistant.interrupt() }
                else -> RoundButton(
                    Icons.Default.Mic,
                    if (ui.phase == Phase.Listening) "Done talking" else "Talk",
                    enabled = ui.config.isSet,
                    hot = ui.phase == Phase.Listening,
                    level = ui.level,
                ) {
                    focus.clearFocus() // put the keyboard away while talking
                    if (micAllowed) vm.assistant.toggleMic(true) else onRequestMic()
                }
            }
        }
    }

    if (showServer) ServerDialog(vm, onDismiss = { showServer = false })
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
private fun SetupPrompt(onSetup: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Connect your assistant", style = MaterialTheme.typography.titleLarge)
                Text(
                    "The assistant runs on your own computer, so your questions never go through anyone else's service. " +
                        "Enter its address and token to link this phone to it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onSetup, Modifier.fillMaxWidth()) { Text("Set up server") }
            }
        }
    }
}

@Composable
private fun Bubble(message: ChatMessage) {
    val scheme = MaterialTheme.colorScheme
    val mine = message.fromUser
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .inkShadow(shape, 3.dp, inkShadowColor())
                .clip(shape)
                .background(if (mine) scheme.onBackground else scheme.surface)
                .border(BorderStroke(2.dp, inkLine()), shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(message.text, color = if (mine) scheme.background else scheme.onSurface, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** One line above the box: what the assistant is doing now, or a note about what just went wrong. */
@Composable
private fun PhaseLine(phase: Phase, level: Float, notice: String?, onDismissNotice: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pulse by rememberInfiniteTransition(label = "phase").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse",
    )
    val text = when (phase) {
        Phase.Listening -> "Listening… tap the mic when you're done"
        Phase.Thinking -> "Thinking…"
        Phase.Speaking -> "Speaking… tap stop to interrupt"
        Phase.Idle -> null
    }
    when {
        text != null -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.size(10.dp).graphicsLayer { alpha = if (phase == Phase.Listening) 0.45f + 0.55f * level else pulse }
                    .background(scheme.primary, CircleShape),
            )
            Text(text, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        }
        notice != null -> Text(
            notice,
            Modifier.fillMaxWidth().clickable(onClick = onDismissNotice).padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            color = scheme.primary,
        )
    }
}

/** The round mic / send / stop button. While listening it turns vermilion and swells with your voice. */
@Composable
private fun RoundButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean = true,
    hot: Boolean = false,
    level: Float = 0f,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val swell by animateFloatAsState(1f + 0.18f * level, tween(80), label = "swell")
    val fill = when {
        !enabled -> scheme.onBackground.copy(alpha = 0.18f)
        hot -> scheme.primary
        else -> scheme.onBackground
    }
    Box(
        Modifier
            .size(56.dp)
            .scale(swell)
            .inkShadow(CircleShape, 3.dp, inkShadowColor())
            .clip(CircleShape)
            .background(fill)
            .border(BorderStroke(2.dp, if (enabled) scheme.outline else scheme.outlineVariant), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = if (hot) scheme.onPrimary else scheme.background)
    }
}

@Composable
private fun ServerDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val ui by vm.assistant.ui.collectAsStateValue()
    var address by remember { mutableStateOf(ui.config.address) }
    var token by remember { mutableStateOf(ui.config.token) }
    var speak by remember { mutableStateOf(ui.config.speakReplies) }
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speak answers aloud", Modifier.weight(1f))
                    Switch(checked = speak, onCheckedChange = { speak = it })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                error = vm.assistant.saveServer(address, token, speak)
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
