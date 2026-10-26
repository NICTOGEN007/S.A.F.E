package com.studyplanner.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

    // Re-lock whenever the app leaves the foreground, so a backgrounded app is sealed.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (recoveryToShow == null && vm.vaultState.value == VaultState.UNLOCKED) vm.lock()
    }

    when {
        recoveryToShow != null -> RecoveryCodeScreen(recoveryToShow!!) {
            val pw = pendingRealPassword
            recoveryToShow = null
            pendingRealPassword = null
            if (pw != null) vm.unlock(pw) { pw.fill('\u0000') }
        }

        state == VaultState.NEEDS_SETUP -> SetupScreen { real, decoy, lockdown ->
            pendingRealPassword = real.copyOf()
            vm.setup(real, decoy, lockdown) { code ->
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
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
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
                    "Silently seals the app; only your recovery code reopens it.",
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        ScreenTitle("Your recovery code")
        Text(
            "Write this down and keep it somewhere safe that is NOT your phone. It's the only way to " +
                "recover your data if you forget your password or get locked out, and it's how you " +
                "reopen the app after lockdown. It won't be shown again.",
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

    // Pick up a laptop-issued unlock as soon as the lock screen is shown.
    LaunchedEffect(Unit) { vm.checkRemoteUnlock() }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        ScreenTitle("Study Planner")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!useRecovery) {
                    GlassField(
                        password, { password = it; error = false }, "Password",
                        Modifier.fillMaxWidth(), isError = error,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (error) Text("Incorrect", color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = {
                            val pw = password.toCharArray()
                            vm.unlock(pw) { result ->
                                pw.fill('\u0000')
                                if (result == UnlockResult.FAILED) error = true
                            }
                        },
                        enabled = password.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Unlock") }
                    TextButton(onClick = { useRecovery = true }) { Text("Use recovery code") }
                } else {
                    GlassField(
                        recovery, { recovery = it; error = false }, "Recovery code",
                        Modifier.fillMaxWidth(), isError = error,
                    )
                    if (error) Text("That code didn't work", color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = {
                            val code = RecoveryCode.normalize(recovery)
                            vm.unlockWithRecovery(code) { result ->
                                code.fill('\u0000')
                                if (result == UnlockResult.FAILED) error = true
                            }
                        },
                        enabled = recovery.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Unlock with recovery code") }
                    TextButton(onClick = { useRecovery = false }) { Text("Back to password") }
                }
            }
        }
    }
}
