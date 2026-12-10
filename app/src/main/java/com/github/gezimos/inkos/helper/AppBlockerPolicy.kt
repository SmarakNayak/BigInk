package com.github.gezimos.inkos.helper

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure policy and timing logic for BigInk's built-in App Blocker.
 *
 * Rules:
 * 1. Scheduled block window (default 9:00 PM - 9:00 AM, supports overnight wrap-around).
 * 2. Shared daily time limit across all apps on the banlist (default 30 min/day).
 * 3. Optional temporary emergency snooze (hidden in Settings, unlocked by typing [SNOOZE_PLEDGE]).
 */
object AppBlockerPolicy {

    const val DEFAULT_SCHEDULE_START_MINUTE = 21 * 60 // 9:00 PM
    const val DEFAULT_SCHEDULE_END_MINUTE = 9 * 60    // 9:00 AM
    const val DEFAULT_DAILY_LIMIT_MINUTES = 30
    const val DEFAULT_SNOOZE_MINUTES = 10

    /**
     * Plain ASCII motivational pledge required to activate an emergency snooze.
     * Deliberately uses only letters, spaces, and periods so any mobile keyboard can type it.
     */
    const val SNOOZE_PLEDGE =
        "This is a genuine need. My time and attention matter more than a quick scroll. " +
            "I am opening this on purpose and will close it as soon as I am done."

    data class Config(
        val enabled: Boolean,
        val bannedPackages: Set<String>,
        val bannedWebsites: Set<String> = emptySet(),
        val scheduleEnabled: Boolean,
        val scheduleStartMinute: Int,
        val scheduleEndMinute: Int,
        val dailyLimitEnabled: Boolean,
        val dailyLimitMinutes: Int,
        val snoozeDurationMinutes: Int,
        val usedSecondsToday: Long,
        val snoozeUntilMs: Long,
    ) {
        val hasAnyBannedTargets: Boolean
            get() = bannedPackages.isNotEmpty() || bannedWebsites.isNotEmpty()
    }

    sealed interface BlockReason {
        data class Schedule(val endMinuteOfDay: Int) : BlockReason
        data class DailyLimit(val usedSeconds: Long, val limitSeconds: Long) : BlockReason
    }

    sealed interface Decision {
        data class Allowed(
            val remainingDailyMs: Long? = null,
            val msUntilScheduleStart: Long? = null,
            val snoozeRemainingMs: Long? = null,
        ) : Decision {
            /** Exact delay until this app must be blocked if it stays in the foreground. */
            fun nextCheckDelayMs(): Long? {
                if (snoozeRemainingMs != null) return snoozeRemainingMs.coerceAtLeast(250L)
                val candidates = listOfNotNull(remainingDailyMs, msUntilScheduleStart)
                return candidates.minOrNull()?.coerceAtLeast(250L)
            }
        }

        data class Blocked(val reason: BlockReason) : Decision
    }

    /** Returns local calendar date key `YYYY-MM-DD` for daily usage rollover. */
    fun dateKey(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** Minute of day in [0, 1439]. */
    fun minuteOfDay(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Int {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    /**
     * Checks whether [nowMinute] falls inside [startMinute, endMinute).
     * Handles overnight wrap-around (e.g. 21:00 -> 09:00) and 24-hour blocks (start == end).
     */
    fun isInScheduleWindow(nowMinute: Int, startMinute: Int, endMinute: Int): Boolean {
        val now = nowMinute.coerceIn(0, 1439)
        val start = startMinute.coerceIn(0, 1439)
        val end = endMinute.coerceIn(0, 1439)
        return when {
            start == end -> true
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }

    /**
     * Milliseconds from [nowMs] until the next occurrence of [startMinute] (0..1439) in [timeZone].
     * Always returns a positive duration (> 0).
     */
    fun millisUntilMinuteOfDay(
        nowMs: Long,
        targetMinute: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val target = targetMinute.coerceIn(0, 1439)
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, target / 60)
            set(Calendar.MINUTE, target % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return (cal.timeInMillis - nowMs).coerceAtLeast(1L)
    }

    /**
     * Normalizes user input (URL or bare domain) into a clean lowercase domain for the banlist.
     * Strips scheme, `www.` / `m.` / `mobile.` prefixes, path/query/fragment, and port.
     * Returns null if the input does not look like a valid domain.
     */
    fun normalizeDomain(raw: String): String? {
        val trimmed = raw.trim().lowercase(Locale.US)
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val noScheme = trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("//")
        val authority = noScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfter('@')
            .substringBefore(':')
            .trimEnd('.')
        val stripped = when {
            authority.startsWith("www.") -> authority.removePrefix("www.")
            authority.startsWith("mobile.") -> authority.removePrefix("mobile.")
            authority.startsWith("m.") -> authority.removePrefix("m.")
            else -> authority
        }
        if (stripped.length < 3 || !stripped.contains('.')) return null
        if (stripped.startsWith('.') || stripped.endsWith('.') || stripped.contains("..")) return null
        val domainRegex = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")
        return if (domainRegex.matches(stripped)) stripped else null
    }

    /**
     * Extracts the lowercase host from a browser address bar string (which may omit `https://`,
     * e.g. `m.youtube.com/watch?v=...` or `reddit.com/r/android`). Returns null for search queries
     * or internal browser pages like `chrome://` / `about:blank`.
     */
    fun extractHostFromUrlBar(rawUrlBarText: String): String? {
        val trimmed = rawUrlBarText.trim().lowercase(Locale.US)
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        if (trimmed.startsWith("about:") || trimmed.startsWith("chrome:") ||
            trimmed.startsWith("chrome-native:") || trimmed.startsWith("file:") ||
            trimmed.startsWith("javascript:") || trimmed.startsWith("data:")
        ) {
            return null
        }
        val noScheme = trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("//")
        val host = noScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfter('@')
            .substringBefore(':')
            .trimEnd('.')
        if (!host.contains('.') || host.startsWith('.') || host.endsWith('.')) return null
        return host
    }

    /**
     * Returns the matched banlist domain if [urlBarText] resolves to a banned domain or any of its
     * subdomains (e.g. `old.reddit.com` or `m.youtube.com`), or null otherwise.
     */
    fun matchingBannedWebsite(urlBarText: String, bannedWebsites: Set<String>): String? {
        if (bannedWebsites.isEmpty()) return null
        val host = extractHostFromUrlBar(urlBarText) ?: return null
        for (rawBanned in bannedWebsites) {
            val banned = rawBanned.trim().lowercase(Locale.US)
            if (banned.isEmpty()) continue
            if (host == banned || host.endsWith(".$banned")) {
                return banned
            }
        }
        return null
    }

    /** Evaluates whether a matched banned website should be blocked right now. */
    fun evaluateWebsite(
        config: Config,
        matchedDomain: String,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Decision {
        if (!config.enabled || matchedDomain.isBlank()) return Decision.Allowed()
        return evaluateActiveRules(config, nowMs, timeZone)
    }

    /** Evaluates whether [packageName] should be blocked right now. */
    fun evaluate(
        config: Config,
        packageName: String,
        selfPackage: String,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Decision {
        if (!config.enabled) return Decision.Allowed()
        if (packageName.isBlank() || packageName == selfPackage || packageName == "com.android.systemui") {
            return Decision.Allowed()
        }
        if (packageName !in config.bannedPackages) {
            return Decision.Allowed()
        }
        return evaluateActiveRules(config, nowMs, timeZone)
    }

    private fun evaluateActiveRules(
        config: Config,
        nowMs: Long,
        timeZone: TimeZone,
    ): Decision {
        // Active emergency snooze bypasses both schedule and daily limit until its deadline.
        if (config.snoozeUntilMs > nowMs) {
            return Decision.Allowed(snoozeRemainingMs = config.snoozeUntilMs - nowMs)
        }

        val nowMin = minuteOfDay(nowMs, timeZone)
        if (config.scheduleEnabled && isInScheduleWindow(nowMin, config.scheduleStartMinute, config.scheduleEndMinute)) {
            return Decision.Blocked(BlockReason.Schedule(config.scheduleEndMinute))
        }

        val limitSec = config.dailyLimitMinutes.coerceAtLeast(1) * 60L
        if (config.dailyLimitEnabled && config.usedSecondsToday >= limitSec) {
            return Decision.Blocked(BlockReason.DailyLimit(config.usedSecondsToday, limitSec))
        }

        val remainingDailyMs = if (config.dailyLimitEnabled) {
            ((limitSec - config.usedSecondsToday).coerceAtLeast(0L)) * 1000L
        } else {
            null
        }
        val msUntilSchedule = if (config.scheduleEnabled) {
            millisUntilMinuteOfDay(nowMs, config.scheduleStartMinute, timeZone)
        } else {
            null
        }
        return Decision.Allowed(
            remainingDailyMs = remainingDailyMs,
            msUntilScheduleStart = msUntilSchedule,
            snoozeRemainingMs = null,
        )
    }

    /**
     * Returns whether loosening/disabling rules is currently locked (during active quiet hours or
     * after the shared daily limit is reached, unless an emergency snooze is currently active).
     */
    fun isEditingLocked(
        config: Config,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        if (!config.enabled || !config.hasAnyBannedTargets) return false
        if (config.snoozeUntilMs > nowMs) return false
        if (config.scheduleEnabled && isInScheduleWindow(
                minuteOfDay(nowMs, timeZone),
                config.scheduleStartMinute,
                config.scheduleEndMinute
            )
        ) {
            return true
        }
        if (config.dailyLimitEnabled) {
            val limitSec = config.dailyLimitMinutes.coerceAtLeast(1) * 60L
            if (config.usedSecondsToday >= limitSec) return true
        }
        return false
    }

    /** Returns the active block reason across the banlist (if any) for status display. */
    fun activeBlockReason(
        config: Config,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): BlockReason? {
        if (!config.enabled || !config.hasAnyBannedTargets) return null
        if (config.snoozeUntilMs > nowMs) return null
        if (config.scheduleEnabled && isInScheduleWindow(
                minuteOfDay(nowMs, timeZone),
                config.scheduleStartMinute,
                config.scheduleEndMinute
            )
        ) {
            return BlockReason.Schedule(config.scheduleEndMinute)
        }
        if (config.dailyLimitEnabled) {
            val limitSec = config.dailyLimitMinutes.coerceAtLeast(1) * 60L
            if (config.usedSecondsToday >= limitSec) {
                return BlockReason.DailyLimit(config.usedSecondsToday, limitSec)
            }
        }
        return null
    }

    /** Case-insensitive whitespace-normalized pledge check. */
    fun matchesPledge(typed: String): Boolean {
        val normalize = { s: String ->
            s.trim()
                .replace(Regex("\\s+"), " ")
                .lowercase(Locale.US)
        }
        return normalize(typed) == normalize(SNOOZE_PLEDGE)
    }

    /**
     * Detects paste / large multi-character insertion so the pledge must genuinely be typed.
     * Allows normal single-keystroke typing and small IME swipe/autocorrect commits up to 12 chars?
     * Actually, strict threshold of 3 chars blocks paste and swipe-word spam while allowing normal typing
     * and punctuation auto-spacing (e.g. ". " = 2 chars).
     */
    fun isLikelyPaste(previous: String, proposed: String): Boolean {
        val delta = proposed.length - previous.length
        return delta > 3
    }

    fun formatTimeOfDay(minuteOfDay: Int, is24Hour: Boolean): String {
        val clamped = minuteOfDay.coerceIn(0, 1439)
        val hour24 = clamped / 60
        val minute = clamped % 60
        return if (is24Hour) {
            String.format(Locale.US, "%02d:%02d", hour24, minute)
        } else {
            val amPm = if (hour24 < 12) "AM" else "PM"
            val hour12 = when {
                hour24 == 0 -> 12
                hour24 > 12 -> hour24 - 12
                else -> hour24
            }
            String.format(Locale.US, "%d:%02d %s", hour12, minute, amPm)
        }
    }

    fun formatMinutesCompact(totalMinutes: Int): String {
        val m = totalMinutes.coerceAtLeast(0)
        val hours = m / 60
        val mins = m % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins}m"
        }
    }

    fun formatSecondsCompact(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0L)
        val hours = s / 3600
        val mins = (s % 3600) / 60
        val secs = s % 60
        return when {
            hours > 0 -> "${hours}h ${mins}m"
            mins > 0 -> "${mins}m"
            s > 0 -> "${secs}s"
            else -> "0m"
        }
    }
}
