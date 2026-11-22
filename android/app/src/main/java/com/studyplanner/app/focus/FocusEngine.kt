package com.studyplanner.app.focus

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.inputmethod.InputMethodManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.recording.EventLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** What the focus lock is doing, for the Focus screen. */
sealed interface FocusStatus {
    /** S.A.F.E isn't the device owner yet: the one-time USB setup hasn't been done. */
    data object NotSetUp : FocusStatus

    /** Set up. While [lifted], nothing is blocked (after an answered call or the week's wait) until a number is entered. */
    data class Active(val banned: Int, val blocked: Int, val lifted: Boolean = false) : FocusStatus
}

/** An app as the Focus screen shows it. */
data class FocusApp(
    val packageName: String,
    val label: String,
    val isGame: Boolean,
    val essential: Boolean,
)

/**
 * The focus lock, enforced by Android itself through S.A.F.E's device-owner rights.
 *
 * Banned apps (Instagram, apps that declare themselves games) and blocked apps are *suspended*: greyed out, refused if opened, and closed if
 * open. Android holds that itself, so it stays in force if S.A.F.E is stopped or the phone restarts. Chrome is told,
 * through its managed settings, to refuse Instagram's site, the big game sites and any added. Every other app is left
 * alone.
 *
 * As long as S.A.F.E is device owner it can't be uninstalled, force-stopped or cleared, and no other user or Secure Folder (which the bans
 * wouldn't reach) can be added; safe mode and factory reset from Settings are off. The only way to turn it off is an
 * answered call to the trusted person ([unlockByCall]) or a week's wait ([FocusPlan.requestWeekUnlock]), and those only
 * lift the blocks: the lists stay, and entering a number brings them back. During testing a USB command can remove the
 * lock completely ([FocusRemoveReceiver]).
 *
 * Battery: there's no polling and no timer. [apply] runs when something changes: S.A.F.E opens, an app is installed
 * ([FocusWatchService]), the phone starts, a rare safety check ([FocusWorker]), and when a waiting unblock comes due.
 */
object FocusEngine {
    private const val TAG = "FocusEngine"
    private const val REQUEST_CODE = 4300
    // Ids are listed in ShakeService: 1008 is this one.
    private const val WEEK_UP_ID = 1008
    const val CHROME = "com.android.chrome"

    private val _status = MutableStateFlow<FocusStatus>(FocusStatus.NotSetUp)
    val status: StateFlow<FocusStatus> = _status.asStateFlow()

    /**
     * Held the whole time the lock exists. Date and time can't be set by hand, so the week's wait can't be skipped by
     * moving the clock (automatic network time keeps working).
     */
    private val STANDING = listOf(
        UserManager.DISALLOW_CONFIG_DATE_TIME,
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_FACTORY_RESET,
    )

    // Restrictions an earlier build of the lock set and this one doesn't: cleared, so nothing is left behind.
    private val RETIRED = listOf(UserManager.DISALLOW_INSTALL_APPS)

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)
    private fun admin(context: Context) = ComponentName(context, FocusAdmin::class.java)

    fun isSetUp(context: Context): Boolean = runCatching { dpm(context).isDeviceOwnerApp(context.packageName) }.getOrDefault(false)

    /**
     * Brings the phone in line with the rules. Cheap: a few calls to Android, no waiting. Never throws: it runs on boot
     * and from receivers next to unrelated work (alarms, to-dos), which a focus-lock failure mustn't take down.
     */
    @Synchronized
    fun apply(context: Context) {
        runCatching { applyNow(context.applicationContext) }.onFailure { Log.e(TAG, "Couldn't apply the focus lock", it) }
    }

    private fun applyNow(app: Context) {
        if (!isSetUp(app)) {
            FocusRulesStore.load(app)
            _status.value = FocusStatus.NotSetUp
            return
        }
        val now = System.currentTimeMillis()
        if (FocusRulesStore.isNew(app)) EventLog.add(app, "Focus lock set up")
        // Any browser S.A.F.E hasn't seen before goes on the blocked list (Chrome is the only one that can be told to
        // refuse sites), however late it was installed. One you unblock stays unblocked.
        val browsers = browsers(app) - CHROME - essentials(app)
        val rules = FocusRulesStore.update(app) { FocusPlan.blockNewBrowsers(FocusPlan.settle(it, now), browsers) }
        if (FocusPlan.weekUnlockDue(rules, now)) {
            FocusRulesStore.update(app) { FocusPlan.liftBlocks(it) }
            EventLog.add(app, "Focus: blocks lifted after the 7-day wait")
            notifyWeekUp(app)
            applyNow(app)
            return
        }
        val dpm = dpm(app)
        val admin = admin(app)
        val apps = installedApps(app)
        val essentials = essentials(app)
        val target = FocusPlan.toSuspend(apps, rules, essentials, now)

        runCatching {
            dpm.setUninstallBlocked(admin, app.packageName, true)
            // No "Force stop" or "Clear storage" for S.A.F.E in Settings: stopping it would stop the install watcher.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dpm.setUserControlDisabledPackages(admin, listOf(app.packageName))
            STANDING.forEach { dpm.addUserRestriction(admin, it) }
            RETIRED.forEach { dpm.clearUserRestriction(admin, it) }
        }.onFailure { Log.w(TAG, "Couldn't set the restrictions", it) }

        // Free apps no longer meant to be blocked, then (re)block the rest. Blocking all of them again each time is one
        // cheap call, and catches an app that was uninstalled and installed again (which clears its block).
        val previously = readSuspended(app)
        val release = previously - target
        runCatching { if (release.isNotEmpty()) dpm.setPackagesSuspended(admin, release.toTypedArray(), false) }
        val refused = runCatching {
            if (target.isNotEmpty()) dpm.setPackagesSuspended(admin, target.toTypedArray(), true).toSet() else emptySet()
        }.getOrDefault(emptySet())
        val suspended = target - refused
        if (suspended != previously) {
            writeSuspended(app, suspended)
            EventLog.add(app, "Focus: ${suspended.size} apps blocked")
        }

        if (!rules.paused) {
            runCatching { dpm.setApplicationRestrictions(admin, CHROME, chromeRules(FocusPlan.chromeSites(rules))) }
                .onFailure { Log.w(TAG, "Couldn't set Chrome's blocked sites", it) }
        }

        if (rules.paused) {
            runCatching { dpm.setApplicationRestrictions(admin, CHROME, Bundle()) }
        }

        val installed = apps.map { it.packageName }.toSet()
        _status.value = FocusStatus.Active(
            banned = apps.count { it.packageName !in essentials && FocusPlan.isBanned(it, rules) },
            blocked = (rules.blocked intersect installed).size,
            lifted = rules.paused,
        )

        val next = FocusPlan.nextUnblockAt(rules)
        if (next == null) cancelAlarm(app) else scheduleAt(app, next)
        // While the blocks are lifted there's nothing to watch for: the watcher sleeps until they're back.
        if (rules.paused) FocusWatchService.stop(app) else FocusWatchService.ensureRunning(app)
        FocusWorker.schedule(app)
    }

    // --- the one way out: an answered call to the trusted person ---

    /** What came of trying to lift the blocks with a call. */
    enum class CallUnlock { NoNumber, NoCallLogAccess, NoAnsweredCall, Unlocked, Failed }

    /**
     * Lifts every block if the call log shows an answered call to the trusted number in the last hour
     * ([FocusPlan.callUnlocks]). Nothing is deleted and S.A.F.E stays device owner; entering a number again brings the
     * blocks back. The call log is read only for that, only around now, and nothing from it is kept.
     */
    @Synchronized
    fun unlockByCall(context: Context): CallUnlock =
        runCatching { unlockByCallNow(context.applicationContext) }.getOrElse { Log.e(TAG, "Call unlock failed", it); CallUnlock.Failed }

    private fun unlockByCallNow(app: Context): CallUnlock {
        val now = System.currentTimeMillis()
        val rules = FocusRulesStore.update(app) { FocusPlan.settle(it, now) }
        if (rules.trustedNumber == null) return CallUnlock.NoNumber
        grantCallLog(app)
        val calls = recentCalls(app, now) ?: return CallUnlock.NoCallLogAccess
        if (!FocusPlan.callUnlocks(calls, rules, now)) return CallUnlock.NoAnsweredCall
        FocusRulesStore.update(app) { FocusPlan.liftBlocks(it) }
        EventLog.add(app, "Focus: blocks lifted after an answered call")
        applyNow(app)
        return CallUnlock.Unlocked
    }

    /** The week is up and the blocks lifted, maybe with S.A.F.E closed: say so. */
    private fun notifyWeekUp(context: Context) {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, StudyPlannerApp.ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentTitle("Blocks are lifted")
            .setContentText("Your 7-day wait is over. Enter a number in S.A.F.E to turn them back on.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(WEEK_UP_ID, n) }
    }

    /**
     * Gives up the lock so S.A.F.E can be uninstalled: Android won't uninstall a device owner. Allowed **only while
     * the blocks are lifted** (after an answered call or the week's wait), never while they're on. Uninstalling stays
     * the person's choice: this is only reached from the optional "Uninstall S.A.F.E" button.
     */
    @Synchronized
    fun releaseForUninstall(context: Context): Boolean {
        val app = context.applicationContext
        if (!isSetUp(app)) return true
        if (!FocusRulesStore.load(app).paused) return false
        return remove(app, "to uninstall S.A.F.E, while the blocks were lifted")
    }

    /** As device owner S.A.F.E gives itself call-log access, so there's no prompt to refuse in a weak moment. */
    fun grantCallLog(context: Context) {
        if (!isSetUp(context)) return
        runCatching {
            dpm(context).setPermissionGrantState(
                admin(context), context.packageName, Manifest.permission.READ_CALL_LOG,
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
            )
        }.onFailure { Log.w(TAG, "Couldn't grant call-log access", it) }
    }

    fun hasCallLogAccess(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** Outgoing calls from the last [FocusPlan.CALL_WINDOW_MS]; null without call-log access. */
    private fun recentCalls(context: Context, now: Long): List<FocusPlan.CallRecord>? {
        if (!hasCallLogAccess(context)) return null
        val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE)
        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI, columns,
                "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.TYPE} = ?",
                arrayOf((now - FocusPlan.CALL_WINDOW_MS).toString(), CallLog.Calls.OUTGOING_TYPE.toString()),
                null,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            FocusPlan.CallRecord(
                                number = c.getString(0).orEmpty(),
                                outgoing = c.getInt(1) == CallLog.Calls.OUTGOING_TYPE,
                                durationSec = c.getLong(2),
                                date = c.getLong(3),
                            ),
                        )
                    }
                }
            } ?: emptyList()
        }.getOrNull()
    }

    /**
     * Ends the focus lock completely: every app freed, every restriction lifted, and S.A.F.E stops being the device
     * owner. Reached only by an answered call to the trusted number ([unlockByCall]) and, during testing, by
     * [FocusRemoveReceiver] over USB.
     */
    @Synchronized
    fun remove(context: Context, how: String = "over USB"): Boolean {
        val app = context.applicationContext
        if (!isSetUp(app)) return true
        val dpm = dpm(app)
        val admin = admin(app)
        return runCatching {
            val all = readSuspended(app) + installedApps(app).map { it.packageName }
            if (all.isNotEmpty()) dpm.setPackagesSuspended(admin, all.toTypedArray(), false)
            writeSuspended(app, emptySet())
            // A finished or unused wait mustn't carry over to the next time the lock is set up.
            FocusRulesStore.update(app) { FocusPlan.cancelWeekUnlock(it) }
            (STANDING + RETIRED).forEach { dpm.clearUserRestriction(admin, it) }
            dpm.setApplicationRestrictions(admin, CHROME, Bundle())
            dpm.setUninstallBlocked(admin, app.packageName, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dpm.setUserControlDisabledPackages(admin, emptyList())
            cancelAlarm(app)
            FocusWorker.cancel(app)
            FocusWatchService.stop(app)
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(app.packageName)
            _status.value = FocusStatus.NotSetUp
            EventLog.add(app, "Focus lock removed $how")
            true
        }.onFailure { Log.e(TAG, "Couldn't remove the focus lock", it) }.getOrDefault(false)
    }

    // --- apps ---

    /** Every app with a launcher icon (except S.A.F.E), and whether it's a game. */
    fun installedApps(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .map { InstalledApp(it.packageName, isGame(it)) }
    }

    /**
     * An app is a game when its manifest says so: its category, or the older "is game" flag. Both are optional, and
     * the Play Store doesn't require them (its own category isn't visible on the phone), so a game that doesn't
     * declare itself isn't caught; the person bans it by hand.
     */
    @Suppress("DEPRECATION")
    private fun isGame(info: ApplicationInfo) =
        info.category == ApplicationInfo.CATEGORY_GAME || (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0

    /** The apps the Focus screen lists, by name. */
    fun listApps(context: Context): List<FocusApp> {
        val pm = context.packageManager
        val essentials = essentials(context)
        return installedApps(context).map { a ->
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(a.packageName, 0)).toString() }.getOrDefault(a.packageName)
            FocusApp(a.packageName, label, a.isGame, a.packageName in essentials)
        }.sortedBy { it.label.lowercase() }
    }

    private fun browsers(context: Context): Set<String> =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()

    /**
     * Apps that can never be blocked or banned, so the phone stays usable and safe: S.A.F.E, the home screen, phone,
     * messages, contacts, Settings, the keyboard, the clock (alarms) and the camera.
     */
    fun essentials(context: Context): Set<String> {
        val pm = context.packageManager
        fun handler(intent: Intent): String? =
            runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
                ?.takeIf { it != "android" }
        val set = mutableSetOf(context.packageName)
        handler(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))?.let { set += it }
        handler(Intent(Settings.ACTION_SETTINGS))?.let { set += it }
        handler(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))?.let { set += it }
        handler(Intent(AlarmClock.ACTION_SHOW_ALARMS))?.let { set += it }
        handler(Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI))?.let { set += it }
        handler(Intent(Intent.ACTION_DIAL))?.let { set += it }
        runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let { set += it }
        runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()?.let { set += it }
        runCatching {
            context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.forEach { set += it.packageName }
        }
        return set
    }

    // --- Chrome ---

    /** Chrome's managed settings: refuse these sites and their subdomains (in incognito too). */
    private fun chromeRules(sites: List<String>): Bundle = Bundle().apply { putStringArray("URLBlocklist", sites.toTypedArray()) }

    // --- bookkeeping ---

    private fun suspendedFile(context: Context) = File(FocusRulesStore.dir(context), "suspended.txt")

    private fun readSuspended(context: Context): Set<String> =
        runCatching { suspendedFile(context).readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    private fun writeSuspended(context: Context, pkgs: Set<String>) {
        runCatching { suspendedFile(context).writeText(pkgs.joinToString("\n")) }
    }

    // --- the one alarm: a waiting unblock coming due ---

    private fun scheduleAt(context: Context, at: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(context))
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(context))
        }
    }

    private fun cancelAlarm(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context))
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_CODE, Intent(context, FocusAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
