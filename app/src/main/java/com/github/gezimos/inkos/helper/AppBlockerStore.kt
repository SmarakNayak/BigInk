package com.github.gezimos.inkos.helper

import android.content.Context
import android.text.format.DateFormat
import com.github.gezimos.inkos.R
import com.github.gezimos.inkos.data.Prefs
import com.github.gezimos.inkos.services.ActionService

/**
 * Shared state accessor for the App Blocker across [ActionService], [MainViewModel],
 * and [SettingsFragment]. Handles daily date rollover and combines persisted usage with
 * any live foreground session currently tracked by [ActionService].
 */
object AppBlockerStore {

    @Synchronized
    fun ensureTodayRollover(prefs: Prefs, nowMs: Long = System.currentTimeMillis()): Long {
        val today = AppBlockerPolicy.dateKey(nowMs)
        if (prefs.appBlockerUsageDate != today) {
            prefs.appBlockerUsageDate = today
            prefs.appBlockerUsageSeconds = 0L
        }
        return prefs.appBlockerUsageSeconds
    }

    @Synchronized
    fun addUsageSeconds(prefs: Prefs, deltaSeconds: Long, nowMs: Long = System.currentTimeMillis()): Long {
        val base = ensureTodayRollover(prefs, nowMs)
        if (deltaSeconds <= 0L) return base
        val updated = base + deltaSeconds
        prefs.appBlockerUsageSeconds = updated
        return updated
    }

    fun readConfig(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        extraLiveSeconds: Long? = null,
    ): AppBlockerPolicy.Config {
        val prefs = Prefs(context.applicationContext)
        val persisted = ensureTodayRollover(prefs, nowMs)
        val liveExtra = extraLiveSeconds ?: ActionService.instance()?.liveAppBlockerSessionSeconds() ?: 0L
        return AppBlockerPolicy.Config(
            enabled = prefs.appBlockerEnabled,
            bannedPackages = prefs.appBlockerPackages,
            bannedWebsites = prefs.appBlockerWebsites,
            scheduleEnabled = prefs.appBlockerScheduleEnabled,
            scheduleStartMinute = prefs.appBlockerScheduleStartMinute,
            scheduleEndMinute = prefs.appBlockerScheduleEndMinute,
            dailyLimitEnabled = prefs.appBlockerDailyLimitEnabled,
            dailyLimitMinutes = prefs.appBlockerDailyLimitMinutes,
            snoozeDurationMinutes = prefs.appBlockerSnoozeDurationMinutes,
            usedSecondsToday = persisted + liveExtra.coerceAtLeast(0L),
            snoozeUntilMs = prefs.appBlockerSnoozeUntilMs,
        )
    }

    fun evaluateNow(
        context: Context,
        packageName: String,
        nowMs: Long = System.currentTimeMillis(),
        extraLiveSeconds: Long? = null,
    ): AppBlockerPolicy.Decision {
        val config = readConfig(context, nowMs, extraLiveSeconds)
        return AppBlockerPolicy.evaluate(
            config = config,
            packageName = packageName,
            selfPackage = context.packageName,
            nowMs = nowMs,
        )
    }

    fun activateSnooze(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val prefs = Prefs(context.applicationContext)
        val untilMs = nowMs + prefs.appBlockerSnoozeDurationMinutes.coerceAtLeast(1) * 60_000L
        prefs.appBlockerSnoozeUntilMs = untilMs
        ActionService.instance()?.refreshAppBlocker()
        return untilMs
    }

    fun cancelSnooze(context: Context) {
        val prefs = Prefs(context.applicationContext)
        prefs.appBlockerSnoozeUntilMs = 0L
        ActionService.instance()?.refreshAppBlocker()
    }

    fun resolveAppLabel(context: Context, packageName: String): String {
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().ifBlank { packageName }
        } catch (_: Exception) {
            packageName
        }
    }

    fun formatBlockReason(context: Context, reason: AppBlockerPolicy.BlockReason): String {
        val is24h = DateFormat.is24HourFormat(context)
        return when (reason) {
            is AppBlockerPolicy.BlockReason.Schedule -> {
                val endStr = AppBlockerPolicy.formatTimeOfDay(reason.endMinuteOfDay, is24h)
                context.getString(R.string.app_blocker_reason_schedule_fmt, endStr)
            }
            is AppBlockerPolicy.BlockReason.DailyLimit -> {
                val usedStr = AppBlockerPolicy.formatSecondsCompact(reason.usedSeconds)
                val limitStr = AppBlockerPolicy.formatMinutesCompact((reason.limitSeconds / 60L).toInt())
                context.getString(R.string.app_blocker_reason_daily_limit_fmt, usedStr, limitStr)
            }
        }
    }

    fun formatSummary(context: Context, config: AppBlockerPolicy.Config, nowMs: Long = System.currentTimeMillis()): String {
        if (!config.enabled) return context.getString(R.string.app_blocker_status_off)
        if (!config.hasAnyBannedTargets) return context.getString(R.string.app_blocker_status_no_apps)
        if (config.snoozeUntilMs > nowMs) {
            val leftSec = ((config.snoozeUntilMs - nowMs) / 1000L).coerceAtLeast(1L)
            return context.getString(
                R.string.app_blocker_status_snoozed_fmt,
                AppBlockerPolicy.formatSecondsCompact(leftSec)
            )
        }
        val activeReason = AppBlockerPolicy.activeBlockReason(config, nowMs)
        if (activeReason != null) {
            return formatBlockReason(context, activeReason)
        }
        return if (config.dailyLimitEnabled) {
            val limitSec = config.dailyLimitMinutes * 60L
            val remSec = (limitSec - config.usedSecondsToday).coerceAtLeast(0L)
            context.getString(
                R.string.app_blocker_status_remaining_fmt,
                AppBlockerPolicy.formatSecondsCompact(remSec)
            )
        } else {
            val is24h = DateFormat.is24HourFormat(context)
            context.getString(
                R.string.app_blocker_status_schedule_only_fmt,
                AppBlockerPolicy.formatTimeOfDay(config.scheduleStartMinute, is24h)
            )
        }
    }
}
