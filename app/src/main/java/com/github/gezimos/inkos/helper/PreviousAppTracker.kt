package com.github.gezimos.inkos.helper

/**
 * Pure state machine tracking the last two foreground user apps for Previous-App Quick Toggle.
 *
 * - Visiting Home sets [onHome] = true without overwriting [currentApp] or [previousApp], so
 *   triggering the toggle from Home jumps straight back to [currentApp].
 * - Transient overlays (SystemUI, Control Center, Standby, IMEs, permission dialogs, and the
 *   PreviousAppActivity trampoline itself) are ignored so they never pollute history.
 */
class PreviousAppTracker {

    var currentApp: String? = null
        private set

    var previousApp: String? = null
        private set

    var onHome: Boolean = false
        private set

    fun onForegroundAppChanged(
        packageName: String,
        isHome: Boolean,
        isIgnored: Boolean
    ) {
        if (packageName.isBlank() || isIgnored) return
        if (isHome) {
            onHome = true
            return
        }
        onHome = false
        if (packageName != currentApp) {
            previousApp = currentApp
            currentApp = packageName
        }
    }

    /**
     * Fills missing [currentApp] / [previousApp] slots from usage history ordered newest-first.
     * Never overwrites a live [currentApp] that is already tracked, only fills gaps.
     */
    fun seedFromHistory(recentAppsNewestFirst: List<String>) {
        val distinct = recentAppsNewestFirst
            .asSequence()
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        if (distinct.isEmpty()) return

        if (currentApp == null) {
            currentApp = distinct[0]
            if (previousApp == null && distinct.size > 1) {
                previousApp = distinct[1]
            }
            return
        }

        if (previousApp == null) {
            previousApp = distinct.firstOrNull { it != currentApp }
        }
    }

    /**
     * Returns the package to switch to when the user triggers Previous-App Quick Toggle:
     * - From Home: returns [currentApp] (re-enter the most recent app).
     * - From inside an app: returns [previousApp] (ping-pong A <-> B).
     */
    fun resolveToggleTarget(): String? = if (onHome) currentApp else previousApp

    companion object {
        private val SYSTEM_OR_TRANSIENT_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.android.launcher3",
            "com.xrz.sys.control",
            "com.xrz.standby",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.android.intentresolver",
        )

        fun isSystemOrTransient(
            packageName: String,
            imePackages: Set<String> = emptySet()
        ): Boolean = packageName in SYSTEM_OR_TRANSIENT_PACKAGES || packageName in imePackages
    }
}
