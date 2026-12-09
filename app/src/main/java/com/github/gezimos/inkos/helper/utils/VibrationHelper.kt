package com.github.gezimos.inkos.helper.utils

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.github.gezimos.inkos.data.Prefs

object VibrationHelper {
    enum class Effect { CLICK, PAGE, SELECT, SAVE, SOFT, DEFAULT, LONG_PRESS, AZ_FILTER }

    private var vibrator: Vibrator? = null
    private var prefs: Prefs? = null
    private val lastTrigger = mutableMapOf<Effect, Long>()
    private var enabled: Boolean = true

    fun init(context: Context, p: Prefs) {
        prefs = p
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun throttleMs(effect: Effect): Long = when (effect) {
        Effect.PAGE -> 120L
        Effect.CLICK -> 40L
        Effect.SELECT -> 60L
        Effect.SOFT -> 40L
        Effect.SAVE -> 80L
        Effect.LONG_PRESS -> 300L
        Effect.AZ_FILTER -> 50L
        else -> 50L
    }

    private fun shouldAllowEffect(effect: Effect): Boolean {
        val p = prefs ?: return false
        // Respect global haptic toggle first
        if (!p.hapticFeedback) return false
        return true
    }

    fun trigger(effect: Effect = Effect.DEFAULT) {
        val p = prefs ?: return
        val v = vibrator ?: return
        if (!enabled) return
        if (!shouldAllowEffect(effect)) return
        if (!v.hasVibrator()) return

        val scale = (p.vibrationScale.coerceIn(0, 500)) / 100f
        if (scale <= 0f) return

        val now = System.currentTimeMillis()
        val last = lastTrigger[effect] ?: 0L
        val wait = throttleMs(effect)
        if (now - last < wait) return
        lastTrigger[effect] = now

        val hasAmp = v.hasAmplitudeControl()
        val isDefaultScale = scale == 1.0f

        fun scaledAmp(base: Int): Int =
            if (hasAmp) (base * scale).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE

        fun scaledDur(base: Long, ermMin: Long = 24L): Long {
            val minDur = if (hasAmp) 1L else ermMin
            return (base * scale).toLong().coerceIn(minDur, 250L)
        }

        try {
            val ve = when (effect) {
                Effect.CLICK -> if (isDefaultScale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createOneShot(scaledDur(34L, ermMin = 24L), scaledAmp(180))
                }
                Effect.PAGE -> VibrationEffect.createOneShot(scaledDur(36L, ermMin = 24L), scaledAmp(180))
                Effect.SOFT -> if (hasAmp) {
                    VibrationEffect.createOneShot(scaledDur(10L), scaledAmp(60))
                } else {
                    // ERM motors without amplitude control need >=24ms to spin up perceptibly.
                    VibrationEffect.createOneShot(scaledDur(26L, ermMin = 20L), VibrationEffect.DEFAULT_AMPLITUDE)
                }
                Effect.SELECT -> VibrationEffect.createOneShot(scaledDur(36L, ermMin = 24L), scaledAmp(180))
                Effect.SAVE -> VibrationEffect.createOneShot(scaledDur(45L, ermMin = 28L), scaledAmp(200))
                Effect.AZ_FILTER -> if (isDefaultScale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createOneShot(scaledDur(40L, ermMin = 24L), scaledAmp(180))
                }
                Effect.LONG_PRESS -> if (isDefaultScale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                } else {
                    VibrationEffect.createOneShot(scaledDur(75L, ermMin = 40L), scaledAmp(220))
                }
                Effect.DEFAULT -> VibrationEffect.createOneShot(scaledDur(34L, ermMin = 24L), scaledAmp(180))
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
                v.vibrate(ve, attrs)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ve)
            }
        } catch (_: Exception) {
        }
    }

    fun release() {
        vibrator = null
        prefs = null
        lastTrigger.clear()
    }

    fun setEnabled(on: Boolean) {
        enabled = on
    }

    fun isEnabled(): Boolean = enabled
}
