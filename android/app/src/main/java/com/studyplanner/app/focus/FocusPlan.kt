package com.studyplanner.app.focus

/** An installed app as the focus lock sees it. */
data class InstalledApp(val packageName: String, val isGame: Boolean)

/** The focus lock's decisions, from the rules and the installed apps alone, so they can be unit-tested. */
object FocusPlan {

    /**
     * How long unblocking an app takes. **0 for now, while the lock is being tested**: the plan is 24 hours, so a
     * moment of weakness can't undo a block. Changing it is all that's needed; the waiting is already handled.
     */
    const val UNBLOCK_DELAY_MS = 0L

    /** Instagram and Instagram Lite: banned for good. */
    val INSTAGRAM = setOf("com.instagram.android", "com.instagram.lite")

    /** Sites Chrome always refuses: Instagram on the web, and the big browser-game sites. */
    val BANNED_SITES = listOf(
        "instagram.com",
        "poki.com", "crazygames.com", "miniclip.com", "y8.com", "friv.com", "kizi.com", "agame.com",
        "armorgames.com", "kongregate.com", "coolmathgames.com", "addictinggames.com", "silvergames.com",
        "itch.io", "gameflare.com", "1001games.com", "lagged.com", "slither.io", "krunker.io",
    )

    /** Banned for good: Instagram, any game, or an app the person banned. */
    fun isBanned(app: InstalledApp, rules: FocusRules) =
        app.packageName in INSTAGRAM || app.isGame || app.packageName in rules.banned

    /**
     * The apps to suspend now: banned ones, and blocked ones whose unblocking hasn't come due. Essentials never, and
     * nothing while the blocks are lifted ([FocusRules.paused]).
     */
    fun toSuspend(apps: Collection<InstalledApp>, rules: FocusRules, essentials: Set<String>, now: Long): Set<String> =
        if (rules.paused) emptySet() else apps.filter { it.packageName !in essentials }
            .filter { isBanned(it, rules) || isBlocked(it.packageName, rules, now) }
            .map { it.packageName }
            .toSet()

    fun isBlocked(pkg: String, rules: FocusRules, now: Long): Boolean {
        if (pkg !in rules.blocked) return false
        val freeAt = rules.unblocking[pkg] ?: return true
        return now < freeAt
    }

    /** Asks for [pkg] to be unblocked: at once while [delayMs] is 0, else it waits that long. */
    fun requestUnblock(rules: FocusRules, pkg: String, now: Long, delayMs: Long = UNBLOCK_DELAY_MS): FocusRules =
        if (delayMs <= 0) {
            rules.copy(blocked = rules.blocked - pkg, unblocking = rules.unblocking - pkg)
        } else {
            rules.copy(unblocking = rules.unblocking + (pkg to (rules.unblocking[pkg] ?: (now + delayMs))))
        }

    /**
     * Puts browsers S.A.F.E hasn't seen before on the blocked list: only Chrome can be told to refuse Instagram's site
     * and the game sites. A browser seen before isn't touched, so one the person unblocked stays unblocked.
     */
    fun blockNewBrowsers(rules: FocusRules, browsers: Set<String>): FocusRules {
        val new = browsers - rules.seenBrowsers
        if (new.isEmpty()) return rules
        return rules.copy(blocked = rules.blocked + new, seenBrowsers = rules.seenBrowsers + new)
    }

    /** Blocks [pkg] (again): blocking is always immediate, and cancels any unblocking on the way. */
    fun block(rules: FocusRules, pkg: String): FocusRules =
        rules.copy(blocked = rules.blocked + pkg, unblocking = rules.unblocking - pkg)

    /** Drops unblocks that have come due, so the rules say what's really in force. */
    fun settle(rules: FocusRules, now: Long): FocusRules {
        val due = rules.unblocking.filterValues { it <= now }.keys
        if (due.isEmpty()) return rules
        return rules.copy(blocked = rules.blocked - due, unblocking = rules.unblocking - due)
    }

    /** When the next waiting unblock or the week's wait comes due, if any: the only moments the lock has to wake for. */
    fun nextUnblockAt(rules: FocusRules): Long? =
        (rules.unblocking.values + listOfNotNull(rules.weekUnlockAt.takeIf { it > 0 })).minOrNull()

    // --- the second way out: wait a week ---

    const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L

    /** Starts the week's wait. Asking again while it runs changes nothing: it never shortens or restarts. */
    fun requestWeekUnlock(rules: FocusRules, now: Long): FocusRules =
        if (rules.weekUnlockAt > 0) rules else rules.copy(weekUnlockAt = now + WEEK_MS)

    /** Cancels the wait. Nothing of it is kept: starting again means a whole new week. */
    fun cancelWeekUnlock(rules: FocusRules): FocusRules = rules.copy(weekUnlockAt = 0)

    fun weekUnlockDue(rules: FocusRules, now: Long): Boolean = rules.weekUnlockAt in 1..now

    // --- the one way out: calling the trusted person ---

    /** How long after the call S.A.F.E still accepts it. */
    const val CALL_WINDOW_MS = 60 * 60 * 1000L

    /** An entry from the phone's call log. [durationSec] is how long it was connected: 0 if nobody answered. */
    data class CallRecord(val number: String, val outgoing: Boolean, val durationSec: Long, val date: Long)

    /**
     * Sets the trusted number. It can't be changed while it's in force: only once a call to it has lifted the blocks
     * (which clears it) can another be entered, and entering it brings every block back. Calls made before it was set
     * never count.
     */
    fun setTrustedNumber(rules: FocusRules, number: String, now: Long): FocusRules {
        val clean = cleanNumber(number)
        return if (rules.trustedNumber != null || clean.count { it.isDigit() } < 6) rules
        else rules.copy(trustedNumber = clean, trustedSince = now, paused = false)
    }

    /**
     * Lifts every block after an answered call or the week's wait. Nothing is deleted: the lists stay. The number is
     * used up, and any running wait ends, so the next lifting needs a call to a newly entered number (or a new week).
     */
    fun liftBlocks(rules: FocusRules): FocusRules =
        rules.copy(paused = true, trustedNumber = null, trustedSince = 0, weekUnlockAt = 0)

    /** Just the digits, with a leading "+" kept: no spaces, dashes, or the keyboard's pause (",") and wait (";"). */
    fun cleanNumber(number: String): String {
        val t = number.trim()
        return (if (t.startsWith("+")) "+" else "") + t.filter { it.isDigit() }
    }

    /**
     * True when the call log shows an answered call (connected for at least a second) to the trusted number, made in the
     * last [CALL_WINDOW_MS] and after that number was set.
     */
    fun callUnlocks(calls: List<CallRecord>, rules: FocusRules, now: Long): Boolean {
        val trusted = rules.trustedNumber ?: return false
        val since = maxOf(rules.trustedSince, now - CALL_WINDOW_MS)
        return calls.any { it.outgoing && it.durationSec >= 1 && it.date >= since && it.date <= now && numbersMatch(it.number, trusted) }
    }

    /**
     * Same phone number, however it was written: "+91 98765 43210", "098765-43210" and "9876543210" match (when both
     * have 10 or more digits, the last 10 must agree: the national number). Shorter numbers must match exactly, so
     * dialling just the tail of the trusted number never counts.
     */
    fun numbersMatch(a: String, b: String): Boolean {
        val da = a.filter { it.isDigit() }
        val db = b.filter { it.isDigit() }
        if (da.length < 6 || db.length < 6) return false
        return if (da.length >= 10 && db.length >= 10) da.takeLast(10) == db.takeLast(10) else da == db
    }

    /** Every site Chrome refuses. */
    fun chromeSites(rules: FocusRules): List<String> = (BANNED_SITES + rules.sites).distinct()
}
