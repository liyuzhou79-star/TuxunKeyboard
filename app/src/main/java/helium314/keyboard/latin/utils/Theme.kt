// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.os.Build
import android.content.SharedPreferences
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings

/**
 * Theme mode (v1.0.2, M3E S10): three states, persisted as a string pref.
 * "system" follows the system dark mode, "light" / "dark" pin one side.
 * Upgrades migrate from the old day/night boolean switch (follow system ->
 * system, fixed -> light) so nobody's theme changes on update.
 */
object ThemeMode {
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"

    fun current(prefs: SharedPreferences): String {
        if (!prefs.contains(Settings.PREF_THEME_MODE)) {
            return if (prefs.getBoolean(Settings.PREF_THEME_DAY_NIGHT, Defaults.PREF_THEME_DAY_NIGHT)) SYSTEM else LIGHT
        }
        // v1.0.3 opt (stability): coerce an unknown stored value back to the
        // default instead of passing it on. isDark already treats unknown
        // values as "follow system", but AppearanceScreen looks the mode up
        // with options.first { it.first == current }, which throws on an
        // unknown value and would crash the whole screen on open. Only a
        // corrupt preference (or a value written by another version) can get
        // here; known values pass through unchanged.
        val stored = prefs.getString(Settings.PREF_THEME_MODE, Defaults.PREF_THEME_MODE)
        return if (stored == LIGHT || stored == DARK || stored == SYSTEM) stored else Defaults.PREF_THEME_MODE
    }

    fun isDark(prefs: SharedPreferences, systemDark: Boolean): Boolean = when (current(prefs)) {
        LIGHT -> false
        DARK -> true
        else -> systemDark
    }

    /** Saves the mode and keeps the old day/night boolean in sync for old readers. */
    fun save(prefs: SharedPreferences, mode: String) {
        prefs.edit {
            putString(Settings.PREF_THEME_MODE, mode)
            putBoolean(Settings.PREF_THEME_DAY_NIGHT, mode == SYSTEM)
        }
    }
}

// M3E (2026-12-09): the only place in the app where literal color values may appear.
// UI code must use MaterialTheme.colorScheme / MaterialTheme.shapes tokens instead.
// Palette: M3 baseline (Tonal Spot) seed, expressive shapes.
private val M3E_LIGHT_PRIMARY_CONTAINER = Color(0xFFEADDFF)
private val M3E_LIGHT_ON_PRIMARY_CONTAINER = Color(0xFF21005D)
private val M3E_LIGHT_SECONDARY = Color(0xFF625B71)
private val M3E_LIGHT_TERTIARY = Color(0xFF7D5260)
private val M3E_DARK_PRIMARY_CONTAINER = Color(0xFF4F378B)
private val M3E_DARK_ON_PRIMARY_CONTAINER = Color(0xFFEADDFF)
private val M3E_DARK_SECONDARY = Color(0xFFCCC2DC)
private val M3E_DARK_TERTIARY = Color(0xFFEFB8C8)

/** Expressive shapes: only shape tokens, built once here; UI code uses MaterialTheme.shapes.*. */
val M3eShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp),
    largeIncreased = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(36.dp),
    extraExtraLarge = RoundedCornerShape(44.dp),
)

@Composable
fun Theme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val material3 = Typography()
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(LocalContext.current)
        else dynamicLightColorScheme(LocalContext.current)
    } else {
        // pre-S: no dynamic color; M3E baseline palette, brand accent as primary
        if (dark) darkColorScheme(
            primary = colorResource(R.color.accent),
            primaryContainer = M3E_DARK_PRIMARY_CONTAINER,
            onPrimaryContainer = M3E_DARK_ON_PRIMARY_CONTAINER,
            secondary = M3E_DARK_SECONDARY,
            tertiary = M3E_DARK_TERTIARY,
        )
        else lightColorScheme(
            primary = colorResource(R.color.accent),
            primaryContainer = M3E_LIGHT_PRIMARY_CONTAINER,
            onPrimaryContainer = M3E_LIGHT_ON_PRIMARY_CONTAINER,
            secondary = M3E_LIGHT_SECONDARY,
            tertiary = M3E_LIGHT_TERTIARY,
        )
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = M3eShapes,
        typography = Typography(
            titleLarge = material3.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = material3.titleMedium.copy(fontWeight = FontWeight.Bold),
            titleSmall = material3.titleSmall.copy(fontWeight = FontWeight.Bold)
        ),
        content = content
    )
}

const val previewDark = true
