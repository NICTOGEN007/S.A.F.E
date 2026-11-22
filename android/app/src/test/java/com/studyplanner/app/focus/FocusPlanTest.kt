package com.studyplanner.app.focus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPlanTest {
    private val insta = InstalledApp("com.instagram.android", isGame = false)
    private val game = InstalledApp("com.supercell.clashroyale", isGame = true)
    private val youtube = InstalledApp("com.google.android.youtube", isGame = false)
    private val reddit = InstalledApp("com.reddit.frontpage", isGame = false)
    private val whatsapp = InstalledApp("com.whatsapp", isGame = false)
    private val apps = listOf(insta, game, youtube, reddit, whatsapp)
    private val hour = 3_600_000L

    @Test fun instagramAndGamesAreBannedAndEverythingElseLeftAlone() {
        val target = FocusPlan.toSuspend(apps, FocusRules(), essentials = emptySet(), now = 0)
        assertEquals(setOf(insta.packageName, game.packageName), target)
    }

    @Test fun instagramLiteIsInstagramToo() {
        assertTrue(FocusPlan.isBanned(InstalledApp("com.instagram.lite", false), FocusRules()))
    }

    @Test fun nothingInTheRulesCanUnbanInstagramOrAGame() {
        // Even if somehow on the "blocked" list and unblocked, a ban still holds.
        var rules = FocusPlan.block(FocusRules(), insta.packageName)
        rules = FocusPlan.requestUnblock(rules, insta.packageName, now = 0, delayMs = 0)
        assertTrue(insta.packageName in FocusPlan.toSuspend(apps, rules, emptySet(), 0))
        assertTrue(game.packageName in FocusPlan.toSuspend(apps, FocusRules(), emptySet(), 0))
    }

    @Test fun essentialAppsAreNeverBlocked() {
        val rules = FocusRules(blocked = setOf(whatsapp.packageName), banned = setOf(whatsapp.packageName))
        assertFalse(whatsapp.packageName in FocusPlan.toSuspend(apps, rules, essentials = setOf(whatsapp.packageName), now = 0))
    }

    @Test fun aBlockedAppStaysBlockedUntilUnblocked() {
        val blocked = FocusPlan.block(FocusRules(), reddit.packageName)
        assertTrue(reddit.packageName in FocusPlan.toSuspend(apps, blocked, emptySet(), 0))
        val freed = FocusPlan.requestUnblock(blocked, reddit.packageName, now = 0, delayMs = 0)
        assertFalse(reddit.packageName in FocusPlan.toSuspend(apps, freed, emptySet(), 0))
        assertTrue(freed.blocked.isEmpty())
    }

    @Test fun withADelayUnblockingWaitsAndCanBeCancelled() {
        val blocked = FocusPlan.block(FocusRules(), reddit.packageName)
        val waiting = FocusPlan.requestUnblock(blocked, reddit.packageName, now = 0, delayMs = 24 * hour)
        assertEquals(24 * hour, FocusPlan.nextUnblockAt(waiting))
        assertTrue(FocusPlan.isBlocked(reddit.packageName, waiting, now = 23 * hour)) // still blocked while waiting
        assertFalse(FocusPlan.isBlocked(reddit.packageName, waiting, now = 24 * hour))
        // Asking again doesn't restart (or shorten) the wait.
        assertEquals(24 * hour, FocusPlan.requestUnblock(waiting, reddit.packageName, now = 10 * hour, delayMs = 24 * hour).unblocking[reddit.packageName])
        // Blocking again cancels it.
        assertNull(FocusPlan.nextUnblockAt(FocusPlan.block(waiting, reddit.packageName)))
        // Once due, settling drops it from the rules entirely.
        val settled = FocusPlan.settle(waiting, now = 25 * hour)
        assertTrue(settled.blocked.isEmpty() && settled.unblocking.isEmpty())
        assertEquals(waiting, FocusPlan.settle(waiting, now = hour)) // not yet due: unchanged
    }

    @Test fun chromeAlwaysRefusesInstagramAndGameSitesPlusAnyAdded() {
        val sites = FocusPlan.chromeSites(FocusRules(sites = listOf("tiktok.com", "instagram.com")))
        assertTrue("instagram.com" in sites && "poki.com" in sites && "tiktok.com" in sites)
        assertEquals(sites.size, sites.distinct().size)
    }

    @Test fun rulesSurviveTheirFile() {
        val rules = FocusRules(
            banned = setOf("com.example.slots"),
            blocked = setOf("com.reddit.frontpage", "com.sec.android.app.sbrowser"),
            unblocking = mapOf("com.reddit.frontpage" to 1_795_400_000_000L),
            sites = listOf("tiktok.com"),
        )
        assertEquals(rules, FocusRules.decode(FocusRules.encode(rules)))
        assertEquals(FocusRules(), FocusRules.decode(FocusRules.encode(FocusRules())))
        // A pending unblock for an app that isn't blocked is dropped; garbage is ignored.
        assertEquals(FocusRules(), FocusRules.decode("unblock=com.x,5\nblock=\nnonsense\nunblock=bad"))
    }

    private val min = 60_000L
    private val crush = "+91 98765 43210"
    private val withNumber = FocusPlan.setTrustedNumber(FocusRules(), crush, now = 0)
    private fun call(number: String = "9876543210", sec: Long = 1, at: Long = 10 * min, outgoing: Boolean = true) =
        FocusPlan.CallRecord(number, outgoing, sec, at)

    @Test fun anAnsweredCallToTheTrustedNumberUnlocks() {
        val now = 30 * min
        assertTrue(FocusPlan.callUnlocks(listOf(call(sec = 1)), withNumber, now)) // a single second is enough
        assertFalse(FocusPlan.callUnlocks(listOf(call(sec = 0)), withNumber, now)) // rang out, not answered
        assertFalse(FocusPlan.callUnlocks(listOf(call(number = "9123456789")), withNumber, now)) // someone else
        assertFalse(FocusPlan.callUnlocks(listOf(call(outgoing = false)), withNumber, now)) // they called you
        assertFalse(FocusPlan.callUnlocks(listOf(call(at = now - 2 * hour)), withNumber, now)) // too long ago
        assertFalse(FocusPlan.callUnlocks(emptyList(), withNumber, now))
        assertFalse(FocusPlan.callUnlocks(listOf(call()), FocusRules(), now)) // no number chosen
    }

    @Test fun callsBeforeTheNumberWasSetDontCount() {
        val setAt10 = FocusPlan.setTrustedNumber(FocusRules(), crush, now = 10 * min)
        assertFalse(FocusPlan.callUnlocks(listOf(call(at = 5 * min)), setAt10, now = 20 * min))
        assertTrue(FocusPlan.callUnlocks(listOf(call(at = 15 * min)), setAt10, now = 20 * min))
    }

    @Test fun theNumberIsSetOnceAndCanNeverBeChanged() {
        assertEquals("+919876543210", withNumber.trustedNumber) // stored clean: digits and the leading +
        assertEquals(withNumber, FocusPlan.setTrustedNumber(withNumber, "+91 90000 11111", now = hour))
        // Too short to be a phone number: not saved.
        assertNull(FocusPlan.setTrustedNumber(FocusRules(), "12", now = 0).trustedNumber)
    }

    private val week = FocusPlan.WEEK_MS

    @Test fun theWeeksWaitTakesAWeek() {
        val waiting = FocusPlan.requestWeekUnlock(FocusRules(), now = 0)
        assertEquals(week, waiting.weekUnlockAt)
        assertFalse(FocusPlan.weekUnlockDue(waiting, now = week - 1))
        assertTrue(FocusPlan.weekUnlockDue(waiting, now = week))
        assertFalse(FocusPlan.weekUnlockDue(FocusRules(), now = 10 * week)) // nothing started
        assertEquals(week, FocusPlan.nextUnblockAt(waiting)) // the one alarm wakes for it
    }

    @Test fun askingAgainNeverShortensOrRestartsIt() {
        val waiting = FocusPlan.requestWeekUnlock(FocusRules(), now = 0)
        assertEquals(waiting, FocusPlan.requestWeekUnlock(waiting, now = 3 * 24 * hour))
    }

    @Test fun cancellingMeansAWholeNewWeek() {
        val waiting = FocusPlan.requestWeekUnlock(FocusRules(), now = 0)
        val cancelled = FocusPlan.cancelWeekUnlock(waiting)
        assertEquals(0L, cancelled.weekUnlockAt)
        assertNull(FocusPlan.nextUnblockAt(cancelled))
        // Six days in, cancel, start again: the lock comes off a full week after the restart, not one day later.
        val restarted = FocusPlan.requestWeekUnlock(FocusPlan.cancelWeekUnlock(waiting), now = 6 * 24 * hour)
        assertEquals(6 * 24 * hour + week, restarted.weekUnlockAt)
    }

    @Test fun theWaitSurvivesTheFile() {
        val waiting = FocusPlan.requestWeekUnlock(withNumber, now = 1_795_400_000_000L)
        assertEquals(waiting, FocusRules.decode(FocusRules.encode(waiting)))
    }

    @Test fun browsersAreBlockedTheFirstTimeTheyreSeenEvenIfInstalledLater() {
        val first = FocusPlan.blockNewBrowsers(FocusRules(), setOf("com.sec.android.app.sbrowser"))
        assertTrue("com.sec.android.app.sbrowser" in first.blocked)
        // Firefox installed later is blocked too.
        val later = FocusPlan.blockNewBrowsers(first, setOf("com.sec.android.app.sbrowser", "org.mozilla.firefox"))
        assertTrue("org.mozilla.firefox" in later.blocked)
        // One the person unblocked stays unblocked.
        val unblocked = FocusPlan.requestUnblock(later, "org.mozilla.firefox", now = 0, delayMs = 0)
        val again = FocusPlan.blockNewBrowsers(unblocked, setOf("com.sec.android.app.sbrowser", "org.mozilla.firefox"))
        assertFalse("org.mozilla.firefox" in again.blocked)
        assertEquals(again, FocusRules.decode(FocusRules.encode(again)))
    }

    @Test fun dialingJustTheTailOfTheNumberDoesntCount() {
        assertFalse(FocusPlan.numbersMatch("+91 98765 43210", "6543210"))
        assertFalse(FocusPlan.numbersMatch("+91 98765 43210", "543210"))
        assertTrue(FocusPlan.numbersMatch("+91 98765 43210", "98765 43210"))
        assertTrue(FocusPlan.numbersMatch("2345 6789", "23456789")) // a short landline must match exactly
    }

    @Test fun aNumberWithAPauseOrSpacesIsSavedCleanAndReadsBack() {
        val r = FocusPlan.setTrustedNumber(FocusRules(), " +91 98765-43210,12 ", now = 5)
        assertEquals("+91987654321012", r.trustedNumber)
        assertEquals(r, FocusRules.decode(FocusRules.encode(r)))
        // A file written with a comma in the number still reads the time from the last comma.
        assertEquals("+919876543210,12", FocusRules.decode("trusted=+919876543210,12,77").trustedNumber)
        assertEquals(77L, FocusRules.decode("trusted=+919876543210,12,77").trustedSince)
    }

    @Test fun anAnsweredCallLiftsEveryBlockButDeletesNothing() {
        val rules = FocusPlan.block(withNumber.copy(banned = setOf("com.example.slots")), reddit.packageName)
        val lifted = FocusPlan.liftBlocks(rules)
        assertTrue(lifted.paused)
        assertEquals(emptySet<String>(), FocusPlan.toSuspend(apps, lifted, emptySet(), 0)) // Instagram and games too
        // The lists are kept...
        assertEquals(rules.banned, lifted.banned)
        assertEquals(rules.blocked, lifted.blocked)
        // ...and the number is used up, so the same call can't lift them again later.
        assertNull(lifted.trustedNumber)
        assertFalse(FocusPlan.callUnlocks(listOf(call()), lifted, now = 30 * min))
        assertEquals(lifted, FocusRules.decode(FocusRules.encode(lifted)))
    }

    @Test fun enteringANewNumberBringsEveryBlockBack() {
        val lifted = FocusPlan.liftBlocks(FocusPlan.block(withNumber, reddit.packageName))
        val again = FocusPlan.setTrustedNumber(lifted, "+91 90000 11111", now = 2 * hour)
        assertFalse(again.paused)
        assertEquals(setOf(insta.packageName, game.packageName, reddit.packageName), FocusPlan.toSuspend(apps, again, emptySet(), 2 * hour))
        // Only a call to the new number, made after it was entered, lifts them now.
        assertFalse(FocusPlan.callUnlocks(listOf(call(number = "9876543210", at = 2 * hour + min)), again, now = 2 * hour + 5 * min))
        assertFalse(FocusPlan.callUnlocks(listOf(call(number = "9000011111", at = hour)), again, now = 2 * hour + 5 * min))
        assertTrue(FocusPlan.callUnlocks(listOf(call(number = "9000011111", at = 2 * hour + min)), again, now = 2 * hour + 5 * min))
    }

    @Test fun theWeeksWaitEndsWhenTheBlocksLift() {
        val waiting = FocusPlan.requestWeekUnlock(withNumber, now = 0)
        val lifted = FocusPlan.liftBlocks(waiting)
        assertEquals(0L, lifted.weekUnlockAt)
        assertNull(FocusPlan.nextUnblockAt(lifted))
    }

    @Test fun phoneNumbersMatchHoweverTheyreWritten() {
        assertTrue(FocusPlan.numbersMatch("+91 98765 43210", "09876543210"))
        assertTrue(FocusPlan.numbersMatch("(987) 654-3210", "9876543210"))
        assertFalse(FocusPlan.numbersMatch("+91 98765 43210", "+91 98765 43211"))
        assertFalse(FocusPlan.numbersMatch("112", "112")) // too short to be a person's number
    }

    @Test fun theTrustedNumberSurvivesTheFile() {
        assertEquals(withNumber, FocusRules.decode(FocusRules.encode(withNumber)))
    }

    @Test fun sitesAreTidiedToTheirDomain() {
        assertEquals("instagram.com", FocusRules.normalizeSite("https://www.Instagram.com/reels/"))
        assertEquals("tiktok.com", FocusRules.normalizeSite("tiktok.com"))
        assertNull(FocusRules.normalizeSite("not a site"))
        assertNull(FocusRules.normalizeSite("localhost"))
    }
}
