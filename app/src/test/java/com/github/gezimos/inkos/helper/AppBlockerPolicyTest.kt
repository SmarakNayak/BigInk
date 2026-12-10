package com.github.gezimos.inkos.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AppBlockerPolicyTest {

    private val tz: TimeZone = TimeZone.getTimeZone("Australia/Sydney")

    private fun timeMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
        return Calendar.getInstance(tz).apply {
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun baseConfig(
        enabled: Boolean = true,
        banned: Set<String> = setOf("com.twitter.android", "com.google.android.youtube"),
        scheduleEnabled: Boolean = true,
        startMin: Int = 21 * 60,
        endMin: Int = 9 * 60,
        dailyEnabled: Boolean = true,
        dailyLimitMin: Int = 30,
        usedSec: Long = 0L,
        snoozeUntilMs: Long = 0L,
    ) = AppBlockerPolicy.Config(
        enabled = enabled,
        bannedPackages = banned,
        scheduleEnabled = scheduleEnabled,
        scheduleStartMinute = startMin,
        scheduleEndMinute = endMin,
        dailyLimitEnabled = dailyEnabled,
        dailyLimitMinutes = dailyLimitMin,
        snoozeDurationMinutes = 10,
        usedSecondsToday = usedSec,
        snoozeUntilMs = snoozeUntilMs,
    )

    @Test
    fun overnightScheduleBlocksBetween9pmAnd9am() {
        assertTrue(AppBlockerPolicy.isInScheduleWindow(21 * 60, 21 * 60, 9 * 60))
        assertTrue(AppBlockerPolicy.isInScheduleWindow(23 * 60 + 59, 21 * 60, 9 * 60))
        assertTrue(AppBlockerPolicy.isInScheduleWindow(0, 21 * 60, 9 * 60))
        assertTrue(AppBlockerPolicy.isInScheduleWindow(8 * 60 + 59, 21 * 60, 9 * 60))
        assertFalse(AppBlockerPolicy.isInScheduleWindow(9 * 60, 21 * 60, 9 * 60))
        assertFalse(AppBlockerPolicy.isInScheduleWindow(14 * 60, 21 * 60, 9 * 60))
        assertFalse(AppBlockerPolicy.isInScheduleWindow(20 * 60 + 59, 21 * 60, 9 * 60))
    }

    @Test
    fun daytimeScheduleBlocksInsideRange() {
        assertFalse(AppBlockerPolicy.isInScheduleWindow(8 * 60 + 59, 9 * 60, 17 * 60))
        assertTrue(AppBlockerPolicy.isInScheduleWindow(9 * 60, 9 * 60, 17 * 60))
        assertTrue(AppBlockerPolicy.isInScheduleWindow(16 * 60 + 59, 9 * 60, 17 * 60))
        assertFalse(AppBlockerPolicy.isInScheduleWindow(17 * 60, 9 * 60, 17 * 60))
    }

    @Test
    fun evaluateBlocksDuringQuietHoursEvenWithUnusedDailyBudget() {
        val now = timeMs(2026, 12, 10, 22, 15)
        val decision = AppBlockerPolicy.evaluate(baseConfig(usedSec = 0L), "com.twitter.android", "app.bigink.debug", now, tz)
        assertTrue(decision is AppBlockerPolicy.Decision.Blocked)
        val reason = (decision as AppBlockerPolicy.Decision.Blocked).reason
        assertEquals(AppBlockerPolicy.BlockReason.Schedule(9 * 60), reason)
    }

    @Test
    fun evaluateBlocksWhenSharedDailyLimitExhausted() {
        val now = timeMs(2026, 12, 10, 14, 0)
        val decision = AppBlockerPolicy.evaluate(baseConfig(usedSec = 30 * 60L), "com.google.android.youtube", "app.bigink.debug", now, tz)
        assertTrue(decision is AppBlockerPolicy.Decision.Blocked)
        val reason = (decision as AppBlockerPolicy.Decision.Blocked).reason
        assertEquals(AppBlockerPolicy.BlockReason.DailyLimit(1800L, 1800L), reason)
    }

    @Test
    fun evaluateAllowsDaytimeWithRemainingBudgetAndComputesNextDelay() {
        val now = timeMs(2026, 12, 10, 20, 50) // 10 min before 9pm
        val decision = AppBlockerPolicy.evaluate(baseConfig(usedSec = 5 * 60L), "com.twitter.android", "app.bigink.debug", now, tz)
        assertTrue(decision is AppBlockerPolicy.Decision.Allowed)
        val allowed = decision as AppBlockerPolicy.Decision.Allowed
        assertEquals(25 * 60_000L, allowed.remainingDailyMs)
        assertEquals(10 * 60_000L, allowed.msUntilScheduleStart)
        assertEquals(10 * 60_000L, allowed.nextCheckDelayMs())
    }

    @Test
    fun snoozeTemporarilyAllowsAndUnlocksEditing() {
        val now = timeMs(2026, 12, 10, 22, 0)
        val snoozed = baseConfig(snoozeUntilMs = now + 5 * 60_000L)
        val decision = AppBlockerPolicy.evaluate(snoozed, "com.twitter.android", "app.bigink.debug", now, tz)
        assertTrue(decision is AppBlockerPolicy.Decision.Allowed)
        assertEquals(5 * 60_000L, (decision as AppBlockerPolicy.Decision.Allowed).nextCheckDelayMs())
        assertFalse(AppBlockerPolicy.isEditingLocked(snoozed, now, tz))
    }

    @Test
    fun editingIsLockedDuringQuietHoursOrExhaustedLimit() {
        val quietNow = timeMs(2026, 12, 10, 22, 0)
        assertTrue(AppBlockerPolicy.isEditingLocked(baseConfig(), quietNow, tz))

        val dayNow = timeMs(2026, 12, 10, 14, 0)
        assertFalse(AppBlockerPolicy.isEditingLocked(baseConfig(usedSec = 600L), dayNow, tz))
        assertTrue(AppBlockerPolicy.isEditingLocked(baseConfig(usedSec = 1800L), dayNow, tz))
    }

    @Test
    fun neverBlocksSelfOrSystemUi() {
        val now = timeMs(2026, 12, 10, 22, 0)
        val cfg = baseConfig(banned = setOf("app.bigink.debug", "com.android.systemui"))
        assertTrue(AppBlockerPolicy.evaluate(cfg, "app.bigink.debug", "app.bigink.debug", now, tz) is AppBlockerPolicy.Decision.Allowed)
        assertTrue(AppBlockerPolicy.evaluate(cfg, "com.android.systemui", "app.bigink.debug", now, tz) is AppBlockerPolicy.Decision.Allowed)
    }

    @Test
    fun pledgeMatchingAndPasteDetectionWork() {
        assertTrue(AppBlockerPolicy.matchesPledge(AppBlockerPolicy.SNOOZE_PLEDGE))
        assertTrue(AppBlockerPolicy.matchesPledge("  " + AppBlockerPolicy.SNOOZE_PLEDGE.lowercase() + "  "))
        assertFalse(AppBlockerPolicy.matchesPledge("This is a genuine need."))
        assertFalse(AppBlockerPolicy.isLikelyPaste("This", "This "))
        assertTrue(AppBlockerPolicy.isLikelyPaste("", AppBlockerPolicy.SNOOZE_PLEDGE))
    }

    @Test
    fun domainNormalizationAndSubdomainMatchingWork() {
        assertEquals("reddit.com", AppBlockerPolicy.normalizeDomain("https://www.reddit.com/r/Bigme"))
        assertEquals("youtube.com", AppBlockerPolicy.normalizeDomain("m.youtube.com/shorts/123"))
        assertEquals("x.com", AppBlockerPolicy.normalizeDomain("X.COM"))
        assertEquals("news.ycombinator.com", AppBlockerPolicy.normalizeDomain("https://news.ycombinator.com/"))
        assertEquals(null, AppBlockerPolicy.normalizeDomain("not a domain"))
        assertEquals(null, AppBlockerPolicy.normalizeDomain("localhost"))

        val banned = setOf("reddit.com", "youtube.com", "x.com")
        assertEquals("reddit.com", AppBlockerPolicy.matchingBannedWebsite("old.reddit.com/r/android", banned))
        assertEquals("youtube.com", AppBlockerPolicy.matchingBannedWebsite("https://m.youtube.com/watch?v=1", banned))
        assertEquals("x.com", AppBlockerPolicy.matchingBannedWebsite("x.com/home", banned))
        assertEquals(null, AppBlockerPolicy.matchingBannedWebsite("notx.com/home", banned))
        assertEquals(null, AppBlockerPolicy.matchingBannedWebsite("weather sydney", banned))
        assertEquals(null, AppBlockerPolicy.matchingBannedWebsite("about:blank", banned))
    }

    @Test
    fun websiteEvaluationSharesScheduleAndDailyPool() {
        val cfg = baseConfig(banned = emptySet(), usedSec = 1800L).copy(bannedWebsites = setOf("reddit.com"))
        val dayNow = timeMs(2026, 12, 10, 14, 0)
        assertTrue(AppBlockerPolicy.isEditingLocked(cfg, dayNow, tz))
        val decision = AppBlockerPolicy.evaluateWebsite(cfg, "reddit.com", dayNow, tz)
        assertTrue(decision is AppBlockerPolicy.Decision.Blocked)
    }
}
