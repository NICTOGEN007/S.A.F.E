package com.studyplanner.app.focus

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * What the focus lock blocks. Two kinds of block, and every other app is left alone:
 *  - **Banned for good**: Instagram, every app that declares itself a game (see [FocusPlan.isBanned]) and anything in
 *    [banned]. Nothing in the app can lift a ban.
 *  - **Blocked**: the apps in [blocked], chosen by the person. Unblocking takes [FocusPlan.UNBLOCK_DELAY_MS]: an app
 *    being unblocked waits in [unblocking] (package → when it's freed) and stays blocked until then.
 * [sites] are extra websites Chrome refuses, on top of the banned ones ([FocusPlan.BANNED_SITES]); they can be removed.
 *
 * The one way to turn the whole lock off is an answered call to [trustedNumber] (see [FocusPlan.callUnlocks]), set at
 * [trustedSince]. It can't be changed while it's in force. The second way is to wait a week: the blocks lift at
 * [weekUnlockAt] (0 when no wait is running). Cancelling throws the wait away; starting again means a whole new week.
 *
 * Lifting the blocks ([paused]) deletes nothing: the lists stay, S.A.F.E stays device owner, and the used number is
 * cleared. Entering a number again brings every block back, until a call to that number lifts them again.
 */
data class FocusRules(
    val banned: Set<String> = emptySet(),
    val blocked: Set<String> = emptySet(),
    val unblocking: Map<String, Long> = emptyMap(),
    val sites: List<String> = emptyList(),
    val trustedNumber: String? = null,
    val trustedSince: Long = 0,
    val weekUnlockAt: Long = 0,
    /** Browsers already put on the blocked list once (see [FocusPlan.blockNewBrowsers]). */
    val seenBrowsers: Set<String> = emptySet(),
    /** The blocks are lifted (after an answered call or the week's wait) until a new number is entered. */
    val paused: Boolean = false,
) {
    companion object {
        // A few lines of text rather than JSON, so it reads the same in unit tests (no Android) and on the phone.
        fun encode(r: FocusRules): String = buildString {
            r.banned.sorted().forEach { appendLine("ban=$it") }
            r.blocked.sorted().forEach { appendLine("block=$it") }
            r.unblocking.toSortedMap().forEach { (pkg, at) -> appendLine("unblock=$pkg,$at") }
            r.sites.forEach { appendLine("site=$it") }
            r.trustedNumber?.let { appendLine("trusted=$it,${r.trustedSince}") }
            if (r.weekUnlockAt > 0) appendLine("weekunlock=${r.weekUnlockAt}")
            r.seenBrowsers.sorted().forEach { appendLine("browser=$it") }
            if (r.paused) appendLine("paused=1")
        }

        fun decode(text: String): FocusRules {
            val banned = mutableSetOf<String>()
            val blocked = mutableSetOf<String>()
            val unblocking = mutableMapOf<String, Long>()
            val sites = mutableListOf<String>()
            var trusted: Pair<String, Long>? = null
            var weekUnlockAt = 0L
            val seenBrowsers = mutableSetOf<String>()
            var paused = false
            // The time is after the last comma, so a number that somehow holds a comma still reads back.
            fun numberAndTime(v: String): Pair<String, Long>? {
                val number = v.substringBeforeLast(',')
                val time = v.substringAfterLast(',', "").toLongOrNull() ?: return null
                return if (number.any { it.isDigit() }) number to time else null
            }
            text.lineSequence().forEach { line ->
                val key = line.substringBefore('=', "")
                val value = line.substringAfter('=', "").trim()
                if (value.isEmpty()) return@forEach
                when (key) {
                    "ban" -> banned += value
                    "block" -> blocked += value
                    "unblock" -> {
                        val pkg = value.substringBefore(',')
                        value.substringAfter(',', "").toLongOrNull()?.let { if (pkg.isNotEmpty()) unblocking[pkg] = it }
                    }
                    "site" -> sites += value
                    "trusted" -> trusted = numberAndTime(value)
                    "weekunlock" -> weekUnlockAt = value.toLongOrNull()?.takeIf { it > 0 } ?: 0
                    "browser" -> seenBrowsers += value
                    "paused" -> paused = value == "1"
                }
            }
            // A pending unblock only means something for a blocked app.
            return FocusRules(
                banned, blocked, unblocking.filterKeys { it in blocked }, sites,
                trustedNumber = trusted?.first, trustedSince = trusted?.second ?: 0,
                weekUnlockAt = weekUnlockAt,
                seenBrowsers = seenBrowsers,
                paused = paused,
            )
        }

        /** "Instagram.com/", "https://www.tiktok.com/foo" → "instagram.com", "tiktok.com"; null if it isn't a site. */
        fun normalizeSite(input: String): String? {
            val host = input.trim().lowercase()
                .substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .removePrefix("www.")
                .trimEnd('.')
            return host.takeIf { it.contains('.') && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
        }
    }
}

/**
 * The saved [FocusRules], in `noBackupFilesDir/focus/`. Not in the app's preferences or files: the lockdown wipe
 * deletes those, and wiping must not be a way out of the focus lock. Nothing here is secret.
 */
object FocusRulesStore {
    private val _rules = MutableStateFlow(FocusRules())
    val rules: StateFlow<FocusRules> = _rules.asStateFlow()

    fun dir(context: Context) = File(context.noBackupFilesDir, "focus").apply { mkdirs() }
    private fun file(context: Context) = File(dir(context), "rules.txt")

    /** True before the rules were ever saved (the first time the lock is set up). */
    fun isNew(context: Context) = !file(context).exists()

    @Synchronized
    fun load(context: Context): FocusRules {
        val f = file(context)
        _rules.value = if (f.exists()) runCatching { FocusRules.decode(f.readText()) }.getOrDefault(FocusRules()) else FocusRules()
        return _rules.value
    }

    /** Applies [change] to the saved rules (under a lock, so two quick changes can't undo each other). */
    @Synchronized
    fun update(context: Context, change: (FocusRules) -> FocusRules): FocusRules {
        val next = change(load(context))
        val f = file(context)
        val tmp = File(f.parentFile, "rules.tmp")
        tmp.writeText(FocusRules.encode(next))
        tmp.renameTo(f)
        _rules.value = next
        return next
    }
}
