// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings

/**
 * M3E (2026-12-09): the single vibration entry for the whole app.
 * Every key press, switch toggle, selection and error goes through here;
 * no call site may vibrate on its own anymore.
 * Master switch: the existing [Settings.PREF_VIBRATE_ON] preference
 * ("vibrate_on", same key the Preferences screen already persists).
 * Predefined effects on API 29+, one-shot fallback below that
 * (predefined strength only exists on API 31+).
 */
object Haptics {
    private var vibrator: Vibrator? = null
    private var prefs: SharedPreferences? = null

    @Volatile
    private var doNotDisturb: Boolean = false

    fun init(context: Context) {
        val appContext = context.applicationContext
        prefs = appContext.prefs()
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    val hasVibrator: Boolean get() = vibrator?.hasVibrator() == true

    /** Called by AudioAndHapticFeedbackManager when the ringer mode changes. */
    fun setDoNotDisturb(dnd: Boolean) {
        doNotDisturb = dnd
    }

    /** Master switch: on only when the user enabled vibration and DND allows it. */
    val enabled: Boolean
        get() {
            val p = prefs ?: return false
            if (!p.getBoolean(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)) return false
            if (doNotDisturb && !p.getBoolean(Settings.PREF_VIBRATE_IN_DND_MODE, Defaults.PREF_VIBRATE_IN_DND_MODE))
                return false
            return true
        }

    private fun vibrate(effect: VibrationEffect) {
        if (!enabled) return
        try {
            vibrator?.vibrate(effect)
        } catch (_: Exception) {
            // no vibrator motor on this device: fail silently, never crash
        }
    }

    private fun predefined(id: Int, fallbackMs: Long) {
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                vibrate(VibrationEffect.createPredefined(id))
                return
            } catch (_: Exception) {
                // effect not supported on this device: fall through to one-shot
            }
        }
        oneShot(fallbackMs)
    }

    /** Key press / tap: CLICK. */
    fun click() = predefined(VibrationEffect.EFFECT_CLICK, 20)

    /** Switch toggle / slider step: TICK. */
    fun tick() = predefined(VibrationEffect.EFFECT_TICK, 12)

    /** Long press: HEAVY_CLICK. */
    fun heavyClick() = predefined(VibrationEffect.EFFECT_HEAVY_CLICK, 60)

    /** Success: two quick pulses. */
    fun success() {
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                return
            } catch (_: Exception) {
                // fall through to waveform
            }
        }
        waveform(longArrayOf(0, 40, 80, 40))
    }

    /** Failure: short-long, two pulses. */
    fun error() = waveform(longArrayOf(0, 60, 80, 160))

    /** One-shot vibration, e.g. the keypress-duration preview slider. */
    fun oneShot(durationMs: Long, amplitude: Int = VibrationEffect.DEFAULT_AMPLITUDE) {
        if (!enabled) return
        if (durationMs <= 0) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amp = if (amplitude == VibrationEffect.DEFAULT_AMPLITUDE) amplitude
                else amplitude.coerceIn(1, 255)
                vibrate(VibrationEffect.createOneShot(durationMs.coerceIn(1, 2000), amp))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(durationMs.coerceIn(1, 2000))
            }
        } catch (_: Exception) {
            // no vibrator motor on this device: fail silently, never crash
        }
    }

    /** Waveform vibration: pattern is [vibrate, pause, vibrate, pause...] in ms, repeat = -1 means once. */
    fun waveform(pattern: LongArray, repeat: Int = -1) {
        if (!enabled) return
        if (pattern.isEmpty()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amps = IntArray(pattern.size) { i -> if (i % 2 == 0) VibrationEffect.DEFAULT_AMPLITUDE else 0 }
                vibrate(VibrationEffect.createWaveform(pattern, amps, repeat))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, repeat)
            }
        } catch (_: Exception) {
            // no vibrator motor on this device: fail silently, never crash
        }
    }
}
