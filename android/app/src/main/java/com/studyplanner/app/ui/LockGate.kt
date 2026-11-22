package com.studyplanner.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.studyplanner.app.security.IntruderCamera
import kotlinx.coroutines.launch
import com.studyplanner.app.crypto.RecoveryCode
import com.studyplanner.app.crypto.UnlockResult
import com.studyplanner.app.crypto.VaultState

/**
 * Root gate. Until the vault is unlocked the rest of the app is never composed,
 * so no data can appear. Unlocking routes to the real app or the decoy depending
 * on which password was entered.
 */
@Composable
fun RootScreen(
    vm: MainViewModel,
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
) {
    val state by vm.vaultState.collectAsStateValue()
    var pendingRealPassword by remember { mutableStateOf<CharArray?>(null) }
    var recoveryToShow by remember { mutableStateOf<String?>(null) }
    // Right after setup the app signs itself in with the password just chosen; that takes a few seconds,
    // and the lock screen must not show through while it does.
    var signingIn by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }

    // Re-lock whenever the app leaves the foreground, so a backgrounded app is sealed. A system file picker the app
    // opened itself gets a short grace instead (see MainViewModel.expectPickerTrip).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (recoveryToShow == null && vm.vaultState.value == VaultState.UNLOCKED) vm.onLeftApp()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onReturnedToApp() }

    val destruct by vm.destruct.collectAsStateValue()

    when {
        destruct != null -> SelfDestructScreen(destruct!!.report) { vm.finishSelfDestruct() }

        recoveryToShow != null -> RecoveryCodeScreen(recoveryToShow!!) {
            val pw = pendingRealPassword
            recoveryToShow = null
            pendingRealPassword = null
            if (pw != null) {
                signingIn = true
                vm.unlock(pw) { signingIn = false; pw.fill('\u0000') }
            }
        }

        signingIn -> UnlockingOverlay(if (creating) "Securing" else "Unlocking")

        state == VaultState.NEEDS_SETUP -> SetupScreen { real, decoy, lockdown ->
            pendingRealPassword = real.copyOf()
            creating = true
            signingIn = true
            vm.setup(real, decoy, lockdown) { code ->
                creating = false
                signingIn = false
                recoveryToShow = code
                real.fill('\u0000'); decoy.fill('\u0000'); lockdown.fill('\u0000')
            }
        }

        state == VaultState.LOCKED -> UnlockScreen(vm)

        else -> AppScreen(vm, permissions, onRequestPermissions, onOpenExactAlarmSettings, onRequestBatteryExemption)
    }
}

@Composable
private fun SetupScreen(onCreate: (real: CharArray, decoy: CharArray, lockdown: CharArray) -> Unit) {
    var real by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var decoy by remember { mutableStateOf("") }
    var lockdown by remember { mutableStateOf("") }
    val hide = PasswordVisualTransformation()

    val distinct = setOf(real, decoy, lockdown).size == 3
    val valid = real.length >= 4 && real == confirm &&
        decoy.length >= 4 && lockdown.length >= 4 && distinct

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        ScreenTitle("Set your passwords", "Three different passwords, each at least 4 characters.")

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Real", fontWeight = FontWeight.Bold)
                GlassField(real, { real = it }, "Real password", Modifier.fillMaxWidth(), visualTransformation = hide)
                GlassField(confirm, { confirm = it }, "Confirm real password", Modifier.fillMaxWidth(), visualTransformation = hide)
                if (confirm.isNotEmpty() && real != confirm) {
                    Text("Real passwords don't match", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Decoy", fontWeight = FontWeight.Bold)
                Text(
                    "Opens an innocent planner with none of your data.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                GlassField(decoy, { decoy = it }, "Decoy password", Modifier.fillMaxWidth(), visualTransformation = hide)
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Lockdown", fontWeight = FontWeight.Bold)
                Text(
                    "Typing this on the lock screen instantly and permanently wipes everything on this phone. " +
                        "Cloud copies stay. Choose something you'd never type by accident.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                GlassField(lockdown, { lockdown = it }, "Lockdown password", Modifier.fillMaxWidth(), visualTransformation = hide)
            }
        }

        if (real.isNotEmpty() && decoy.isNotEmpty() && lockdown.isNotEmpty() && !distinct) {
            Text("The three passwords must all be different", color = MaterialTheme.colorScheme.error)
        }

        Button(
            onClick = { onCreate(real.toCharArray(), decoy.toCharArray(), lockdown.toCharArray()) },
            enabled = valid,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Create") }
    }
}

@Composable
private fun RecoveryCodeScreen(code: String, onContinue: () -> Unit) {
    var acknowledged by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        ScreenTitle("Your recovery code")
        Text(
            "Write this down and keep it somewhere safe that is NOT your phone. It's the only way to " +
                "get back in if you forget your password. It won't be shown again.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        GlassCard(Modifier.fillMaxWidth()) {
            Text(
                code,
                modifier = Modifier.padding(22.dp),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        TextButton(onClick = { acknowledged = true }) { Text("I've written it down") }
        Button(onClick = onContinue, enabled = acknowledged, modifier = Modifier.fillMaxWidth()) {
            Text("Continue")
        }
    }
}

@Composable
private fun UnlockScreen(vm: MainViewModel) {
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var useRecovery by remember { mutableStateOf(false) }
    var recovery by remember { mutableStateOf("") }
    // Deriving the key takes a few seconds; the overlay shows the app is working.
    var unlocking by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Every wrong password or recovery code is counted, and photographed when that's switched on (Settings > Security).
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val intruder = remember { IntruderCamera(context, owner) }
    DisposableEffect(Unit) { onDispose { intruder.release() } }
    val scope = rememberCoroutineScope()
    fun wrong() {
        error = true
        scope.launch { intruder.onWrongPassword() }
    }

    // Enter and the button do the same thing, and either one puts the keyboard away at once.
    fun submitPassword() {
        if (password.isEmpty() || unlocking) return
        focus.clearFocus()
        keyboard?.hide()
        val pw = password.toCharArray()
        unlocking = true
        vm.unlock(pw) { result ->
            unlocking = false
            pw.fill('\u0000')
            if (result == UnlockResult.FAILED) wrong()
        }
    }

    fun submitRecovery() {
        if (recovery.isBlank() || unlocking) return
        focus.clearFocus()
        keyboard?.hide()
        val code = RecoveryCode.normalize(recovery)
        unlocking = true
        vm.unlockWithRecovery(code) { result ->
            unlocking = false
            code.fill('\u0000')
            if (result == UnlockResult.FAILED) wrong()
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            OwlBadge(size = 112.dp)
            SafeWordmark(tile = 48.dp)
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!useRecovery) {
                    GlassField(
                        password, { password = it; error = false }, "Password",
                        Modifier.fillMaxWidth(), isError = error,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitPassword() }),
                    )
                    if (error) Text("Incorrect", color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = ::submitPassword,
                        enabled = password.isNotEmpty() && !unlocking,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Unlock") }
                    TextButton(onClick = { useRecovery = true }) { Text("Use recovery code") }
                } else {
                    GlassField(
                        recovery, { recovery = it; error = false }, "Recovery code",
                        Modifier.fillMaxWidth(), isError = error,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitRecovery() }),
                    )
                    if (error) Text("That code didn't work", color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = ::submitRecovery,
                        enabled = recovery.isNotBlank() && !unlocking,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Unlock with recovery code") }
                    TextButton(onClick = { useRecovery = false }) { Text("Back to password") }
                }
            }
        }
    }
    AnimatedVisibility(unlocking, enter = fadeIn(), exit = fadeOut()) { UnlockingOverlay() }
    }
}

/** Full-screen "working" animation: counter-rotating arcs around a pulsing lock. */
@Composable
private fun UnlockingOverlay(label: String = "Unlocking") {
    val transition = rememberInfiniteTransition(label = "unlocking")
    val spin by transition.animateFloat(
        0f, 360f, infiniteRepeatable(tween(1700, easing = LinearEasing)), label = "spin",
    )
    val spinBack by transition.animateFloat(
        360f, 0f, infiniteRepeatable(tween(2900, easing = LinearEasing)), label = "spinBack",
    )
    val pulse by transition.animateFloat(
        0.9f, 1.1f, infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
    )
    val dots by transition.animateFloat(
        0f, 4f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "dots",
    )
    val colors = MaterialTheme.colorScheme

    Box(
        Modifier.fillMaxSize().background(colors.background.copy(alpha = 0.94f)).pointerInput(Unit) {}, // swallow taps while working
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp)) {
            Box(Modifier.size(180.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    fun ring(color: Color, inset: Dp, start: Float, sweep: Float, width: Dp) {
                        val i = inset.toPx()
                        drawArc(
                            color, start, sweep, useCenter = false,
                            topLeft = Offset(i, i), size = Size(size.width - 2 * i, size.height - 2 * i),
                            style = Stroke(width.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    drawCircle(colors.primary.copy(alpha = 0.12f), radius = size.minDimension * 0.30f * pulse)
                    ring(colors.primary, 0.dp, spin, 110f, 5.dp)
                    ring(colors.primary, 0.dp, spin + 180f, 110f, 5.dp)
                    ring(colors.onBackground, 18.dp, spinBack, 80f, 4.dp)
                    ring(colors.onBackground, 18.dp, spinBack + 180f, 80f, 4.dp)
                    ring(colors.secondary, 36.dp, spin * 1.6f, 50f, 3.dp)
                    ring(colors.secondary, 36.dp, spin * 1.6f + 180f, 50f, 3.dp)
                }
                OwlBadge(Modifier.scale(pulse), size = 84.dp)
            }
            Text(
                label + ".".repeat(dots.toInt()),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                modifier = Modifier.width(160.dp),
            )
        }
    }
}
