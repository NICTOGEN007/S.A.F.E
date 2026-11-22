package com.studyplanner.app

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.studyplanner.app.ui.GlassTheme
import com.studyplanner.app.ui.MainViewModel
import com.studyplanner.app.ui.PermissionState
import com.studyplanner.app.focus.FocusEngine
import com.studyplanner.app.phone.QuickCamera
import kotlinx.coroutines.launch
import com.studyplanner.app.phone.ShakeService
import com.studyplanner.app.ui.RootScreen

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshPermissions()
            vm.resumeTimetable()
        }

    private var permissions by mutableStateOf(PermissionState(false, false, false))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()
        if (savedInstanceState == null) offerPairing(intent)
        setContent {
            GlassTheme {
                RootScreen(
                    vm = vm,
                    permissions = permissions,
                    onRequestPermissions = ::requestPermissions,
                    onOpenExactAlarmSettings = ::openExactAlarmSettings,
                    onRequestBatteryExemption = ::requestBatteryExemption,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        offerPairing(intent)
    }

    /** A pairing QR code was scanned: hold it until the real profile is open and the person confirms. */
    private fun offerPairing(intent: Intent?) {
        val link = intent?.dataString ?: return
        vm.offerPairing(link)
        setIntent(Intent()) // keep the token out of the activity's intent
    }

    override fun onStart() {
        super.onStart()
        // Opening the app is the one moment the microphone service may be started,
        // so use it to pick the timetable back up (e.g. after a reboot or a kill).
        vm.resumeTimetable()
        // The phone gestures restart here too if Android stopped them.
        ShakeService.apply(this)
        QuickCamera.appVisible = true
        // The focus lock re-checks itself whenever the app opens (cheap; nothing runs in the background).
        com.studyplanner.app.StudyPlannerApp.appScope.launch { FocusEngine.apply(this@MainActivity) }
    }

    override fun onStop() {
        QuickCamera.appVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        } else {
            true
        }
        val battery = (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        permissions = PermissionState(mic = mic, notifications = notif, exactAlarm = exact, batteryUnrestricted = battery)
    }

    private fun requestPermissions() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun requestBatteryExemption() {
        // Shows the system's "let this app run in the background?" prompt.
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            )
        }
    }
}
