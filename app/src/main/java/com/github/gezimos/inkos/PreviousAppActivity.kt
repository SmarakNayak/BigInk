package com.github.gezimos.inkos

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.github.gezimos.inkos.services.ActionService

/**
 * Zero-UI trampoline activity declared as BigInk's primary LAUNCHER entry so hardware custom
 * buttons (e.g. Bigme Settings -> Custom Key -> Open App -> "Previous App") can invoke
 * [ActionService.switchToPreviousApp] directly in BigInk's already-warm process with no Home
 * flicker and no extra helper APK.
 *
 * When BigInk is not the default Home launcher (or Accessibility is not active), tapping this
 * entry falls back cleanly to opening [MainActivity].
 */
class PreviousAppActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        val service = ActionService.instance()
        if (service != null && isBigInkDefaultHome()) {
            service.switchToPreviousApp()
        } else {
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(mainIntent)
        }
        finish()
        disableTransitions()
    }

    private fun isBigInkDefaultHome(): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName == packageName
    }

    private fun disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
