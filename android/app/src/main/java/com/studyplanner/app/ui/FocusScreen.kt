package com.studyplanner.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.studyplanner.app.focus.FocusApp
import com.studyplanner.app.focus.FocusEngine
import com.studyplanner.app.focus.FocusPlan
import com.studyplanner.app.focus.FocusRules
import com.studyplanner.app.focus.FocusStatus
import com.studyplanner.app.focus.InstalledApp

/**
 * More > Focus: the focus lock. Instagram and games are banned for good; apps the person adds are blocked until they
 * unblock them (instantly for now, after a wait once testing is over). Every other app is left alone. The blocks lift
 * only after an answered call to one trusted person, or a week's wait; nothing is deleted, and entering a number
 * brings them back.
 */
@Composable
fun FocusScreen(vm: MainViewModel, modifier: Modifier) {
    val status by vm.focusStatus.collectAsStateValue()
    val rules by vm.focusRules.collectAsStateValue()
    // Re-read on opening and on coming back, so a game installed meanwhile shows up as banned.
    var refresh by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) { vm.refreshFocus(); refresh++; onPauseOrDispose {} }
    val apps by produceState<List<FocusApp>?>(null, refresh, rules) { value = vm.focusApps() }
    // Kept here, not in the call tile: when the lock comes off the tile goes away, and the result must still show.
    var callResult by remember { mutableStateOf<FocusEngine.CallUnlock?>(null) }
    var confirmUninstall by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var calledNumber by remember { mutableStateOf("") }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoHeader("Focus")
        when (val s = status) {
            FocusStatus.NotSetUp -> SetupTile()
            is FocusStatus.Active -> {
                if (s.lifted) {
                    BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
                        TileLabel("Blocks are lifted")
                        Text("Nothing is blocked", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        TileNote(
                            "Your lists are kept (${s.banned} banned · ${s.blocked} blocked). Enter a number in Call to " +
                                "unlock below and every block comes straight back on.",
                        )
                        TileNote("If you want, you can also uninstall S.A.F.E now. Only while the blocks are lifted.")
                        OutlinedButton(onClick = { confirmUninstall = true }) { Text("Uninstall S.A.F.E") }
                    }
                } else {
                    BentoTile(Modifier.fillMaxWidth(), Bento.Mint) {
                        TileLabel("Focus lock on")
                        Text(
                            "${s.banned} banned · ${s.blocked} blocked",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold,
                        )
                        TileNote("Only these apps are stopped. Every other app works as normal.")
                    }
                }
                val list = apps
                if (list == null) {
                    TileNote("Loading apps…")
                } else {
                    BannedTile(vm, list, rules)
                    BlockedTile(vm, list, rules)
                }
                SitesTile(vm, rules)
                CallUnlockTile(vm, rules) { r -> calledNumber = rules.trustedNumber.orEmpty(); callResult = r }
                if (!rules.paused) WeekUnlockTile(vm, rules)
            }
        }
    }
    callResult?.let { CallResultDialog(it, calledNumber, onDismiss = { callResult = null }) }
    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text("Uninstall S.A.F.E?") },
            text = {
                Text(
                    "The focus lock is removed first, then Android asks you to confirm the uninstall. Uninstalling " +
                        "deletes everything in S.A.F.E on this phone: the vault, recordings and notes. If you cancel " +
                        "Android's prompt, S.A.F.E stays, but without the focus lock (setting it up again needs the USB step).",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = false
                    vm.releaseForUninstall { ok ->
                        if (ok) runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${context.packageName}"))) }
                    }
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = false }) { Text("Keep S.A.F.E") } },
        )
    }
}

/**
 * The way to lift the blocks: call the trusted person. If the call connects, even for a second, every block lifts;
 * nothing is deleted. Entering a number again (here) brings every block back until that number is called.
 */
@Composable
private fun CallUnlockTile(vm: MainViewModel, rules: FocusRules, onResult: (FocusEngine.CallUnlock) -> Unit) {
    val context = LocalContext.current
    var entry by remember { mutableStateOf("") }
    var confirmNumber by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val askCallLog = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.cancelPickerTrip()
        if (ok) { checking = true; vm.unlockByCall { checking = false; onResult(it) } }
    }
    BentoTile(Modifier.fillMaxWidth(), Bento.Lilac) {
        TileLabel("The way to lift the blocks")
        Text("Call to unlock", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
        val number = rules.trustedNumber
        if (number == null) {
            TileNote(
                if (rules.paused) {
                    "Enter a number to turn every block back on. From then on only an answered call to that number " +
                        "lifts them again."
                } else {
                    "Choose one person. To lift the blocks you'll have to call them, and they have to pick up. Even a " +
                        "second counts. The number can't be changed until a call to it has lifted the blocks."
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassField(
                    entry, { entry = it }, "Their phone number",
                    Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                )
                TextButton(
                    onClick = { confirmNumber = entry.trim() },
                    enabled = entry.count { it.isDigit() } >= 6,
                ) { Text(if (rules.paused) "Block again" else "Save", color = Bento.Ink) }
            }
        } else {
            TileNote(
                "Call $number. If they pick up, even for a second, come back here within the hour and tap the button. " +
                    "Every block lifts. Nothing is deleted: to turn the blocks back on, you enter a number again.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))) }
                }) { Text("Call") }
                Button(
                    onClick = {
                        if (FocusEngine.hasCallLogAccess(context)) {
                            checking = true
                            vm.unlockByCall { checking = false; onResult(it) }
                        } else {
                            vm.expectPickerTrip() // the permission prompt mustn't lock the app
                            askCallLog.launch(Manifest.permission.READ_CALL_LOG)
                        }
                    },
                    enabled = !checking,
                    colors = inkButtonColors(),
                ) { Text(if (checking) "Checking…" else "I called, lift the blocks") }
            }
        }
    }
    confirmNumber?.let { n ->
        AlertDialog(
            onDismissRequest = { confirmNumber = null },
            title = { Text("Is $n right?") },
            text = {
                Text(
                    (if (rules.paused) "Every block comes back on now. " else "") +
                        "This number can't be changed until an answered call to it lifts the blocks. Check every digit: " +
                        "with a wrong number, the 7-day wait would be the only way to lift them.",
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.setTrustedNumber(n); entry = ""; confirmNumber = null }) {
                    Text(if (rules.paused) "It's right, block again" else "It's right, save it")
                }
            },
            dismissButton = { TextButton(onClick = { confirmNumber = null }) { Text("Let me check") } },
        )
    }
}

@Composable
private fun SetupTile() {
    BentoTile(Modifier.fillMaxWidth(), Bento.Lemon) {
        TileLabel("Not set up")
        Text("Focus lock", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
        TileNote(
            "Bans Instagram and games for good, including ones installed later, and blocks any other app you " +
                "choose. Android enforces it, so it can't be uninstalled or turned off.",
        )
        TileNote(
            "It needs a one-time setup over USB: sign out of every account in Settings > Accounts and backup " +
                "(no files or photos are touched), connect to a computer, run this, then sign back in:",
        )
        Text(
            "adb shell dpm set-device-owner com.studyplanner.app/.focus.FocusAdmin",
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun FocusApp.asInstalled() = InstalledApp(packageName, isGame)

@Composable
private fun BannedTile(vm: MainViewModel, apps: List<FocusApp>, rules: FocusRules) {
    var picking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<FocusApp?>(null) }
    val banned = apps.filter { !it.essential && FocusPlan.isBanned(it.asInstalled(), rules) }
    BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TileLabel("Banned for good")
                Text("Can't be unbanned", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            }
            IconButton(onClick = { picking = true }) { Icon(Icons.Default.Add, contentDescription = "Ban an app for good") }
        }
        TileNote(
            "Instagram, and every app that tells Android it's a game, including any installed later. Most games do, " +
                "but not all: if one slips through, ban it here with +.",
        )
        if (banned.isEmpty()) TileNote("Nothing installed is banned right now.")
        banned.forEach { app ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(app.label, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Text(
                    when {
                        app.packageName in FocusPlan.INSTAGRAM -> "Instagram"
                        app.isGame -> "Game"
                        else -> "You banned it"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
    if (picking) {
        AppPicker(
            title = "Ban an app for good",
            apps = apps.filter { !it.essential && !FocusPlan.isBanned(it.asInstalled(), rules) },
            onPick = { picking = false; confirm = it },
            onDismiss = { picking = false },
        )
    }
    confirm?.let { app ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Ban ${app.label} for good?") },
            text = { Text("It can never be unbanned from S.A.F.E. If you might want it back, block it instead.") },
            confirmButton = { TextButton(onClick = { confirm = null; vm.banApp(app.packageName) }) { Text("Ban for good") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BlockedTile(vm: MainViewModel, apps: List<FocusApp>, rules: FocusRules) {
    var picking by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val blocked = apps.filter { it.packageName in rules.blocked && !it.essential && !FocusPlan.isBanned(it.asInstalled(), rules) }
    BentoTile(Modifier.fillMaxWidth(), Bento.Lemon) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TileLabel("Blocked")
                Text("Until you unblock them", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            }
            IconButton(onClick = { picking = true }) { Icon(Icons.Default.Add, contentDescription = "Block an app") }
        }
        TileNote(
            if (FocusPlan.UNBLOCK_DELAY_MS <= 0) {
                "Unblocking is instant while you're testing the lock; later it will take 24 hours."
            } else {
                "Unblocking takes 24 hours, so a moment of temptation passes first."
            },
        )
        if (blocked.isEmpty()) TileNote("Nothing blocked. Tap + to block an app.")
        blocked.forEach { app ->
            val freeAt = rules.unblocking[app.packageName]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(app.label, fontWeight = FontWeight.Bold)
                    if (freeAt != null && freeAt > now) TileNote("Unblocks ${whenText(freeAt, now)}")
                }
                if (freeAt != null && freeAt > now) {
                    TextButton(onClick = { vm.blockApp(app.packageName) }) { Text("Keep blocked", color = Bento.Ink) }
                } else {
                    TextButton(onClick = { vm.unblockApp(app.packageName) }) { Text("Unblock", color = Bento.Ink) }
                }
            }
        }
    }
    if (picking) {
        AppPicker(
            title = "Block an app",
            apps = apps.filter { !it.essential && it.packageName !in rules.blocked && !FocusPlan.isBanned(it.asInstalled(), rules) },
            onPick = { picking = false; vm.blockApp(it.packageName) },
            onDismiss = { picking = false },
        )
    }
}

/** A searchable list of apps to choose one from. Essential apps (phone, Settings…) are never offered. */
@Composable
private fun AppPicker(title: String, apps: List<FocusApp>, onPick: (FocusApp) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = apps.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassField(query, { query = it }, "Search apps", Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (shown.isEmpty()) Text("No apps", Modifier.padding(vertical = 8.dp))
                    shown.forEach { app ->
                        Text(
                            app.label,
                            Modifier.fillMaxWidth().clickable { onPick(app) }.padding(vertical = 12.dp),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SitesTile(vm: MainViewModel, rules: FocusRules) {
    var entry by remember { mutableStateOf("") }
    fun add() {
        val site = FocusRules.normalizeSite(entry) ?: return
        entry = ""
        if (site !in FocusPlan.BANNED_SITES) vm.blockSite(site)
    }
    BentoTile(Modifier.fillMaxWidth(), Bento.Blue) {
        TileLabel("Blocked in Chrome")
        Text("Websites", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
        TileNote(
            "Chrome always refuses Instagram and the big game sites (${FocusPlan.BANNED_SITES.size} of them), in " +
                "incognito too. Add any other site to block it there as well.",
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rules.sites.forEach { site ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(site, style = MaterialTheme.typography.labelLarge)
                    IconButton(onClick = { vm.unblockSite(site) }) { Icon(Icons.Default.Close, contentDescription = "Unblock $site") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassField(
                entry, { entry = it }, "Add a site, e.g. tiktok.com",
                Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
            )
            IconButton(onClick = ::add, enabled = FocusRules.normalizeSite(entry) != null) {
                Icon(Icons.Default.Add, contentDescription = "Block this site")
            }
        }
    }
}

// "Sun 29 Nov, 4:42 PM": a week away, the weekday alone would be ambiguous.
private val WEEK_END = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, h:mm a")

/** The second way off: wait a week. Cancelling throws the wait away, so starting again means a whole new week. */
@Composable
private fun WeekUnlockTile(vm: MainViewModel, rules: FocusRules) {
    var confirmStart by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    val at = rules.weekUnlockAt
    BentoTile(Modifier.fillMaxWidth(), Bento.Sky) {
        TileLabel("Or wait a week")
        if (at > 0) {
            Text("Comes off ${WEEK_END.format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            TileNote(
                "Every block lifts then, even if S.A.F.E is closed; your lists are kept. If you cancel, starting again " +
                    "means waiting a whole new week.",
            )
            OutlinedButton(onClick = { confirmCancel = true }) { Text("Cancel the wait") }
        } else {
            Text("7-day wait", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            TileNote(
                "Start it and every block lifts by itself 7 days later; your lists are kept. You can cancel any time, " +
                    "but starting again means a whole new week.",
            )
            OutlinedButton(onClick = { confirmStart = true }) { Text("Start the 7-day wait") }
        }
    }
    if (confirmStart) {
        AlertDialog(
            onDismissRequest = { confirmStart = false },
            title = { Text("Start the 7-day wait?") },
            text = { Text("In 7 days every block lifts. If you change your mind, cancel it before then.") },
            confirmButton = { TextButton(onClick = { confirmStart = false; vm.startWeekUnlock() }) { Text("Start") } },
            dismissButton = { TextButton(onClick = { confirmStart = false }) { Text("Not now") } },
        )
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancel the wait?") },
            text = { Text("The days already waited are lost. Starting again later means a whole new week.") },
            confirmButton = { TextButton(onClick = { confirmCancel = false; vm.cancelWeekUnlock() }) { Text("Cancel it") } },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep waiting") } },
        )
    }
}

@Composable
private fun CallResultDialog(r: FocusEngine.CallUnlock, number: String, onDismiss: () -> Unit) {
    val unlocked = r == FocusEngine.CallUnlock.Unlocked
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (unlocked) "Blocks are lifted" else "Still blocked") },
        text = {
            Text(
                when (r) {
                    FocusEngine.CallUnlock.Unlocked ->
                        "Every app is unblocked. Nothing was deleted: your banned and blocked lists are kept. To turn " +
                            "the blocks back on, enter a number in Call to unlock."
                    FocusEngine.CallUnlock.NoAnsweredCall ->
                        "There's no answered call to $number in the last hour. They have to pick up."
                    FocusEngine.CallUnlock.NoCallLogAccess ->
                        "S.A.F.E can't read the call log to check. Allow it when asked, or in Settings > Apps > S.A.F.E > Permissions."
                    FocusEngine.CallUnlock.NoNumber -> "Choose who to call first."
                    FocusEngine.CallUnlock.Failed -> "Something went wrong. Try again."
                },
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}
