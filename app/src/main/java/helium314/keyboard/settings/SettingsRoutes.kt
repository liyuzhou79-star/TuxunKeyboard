// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

/**
 * The settings routes the NavHost knows (v1.0.9 crash fix).
 *
 * The features panel opens the settings with a route string from an intent
 * extra ("screen", see LatinIME.launchSettings), and SettingsActivity is
 * exported — so any route string can arrive here, including a stale or
 * foreign one. Passing an unknown route to NavHost as the start
 * destination throws IllegalArgumentException at composition and the whole
 * settings screen crashes on launch. Only a known route is accepted; a
 * prefix route (colors/, subtype/, ...) additionally needs a non-empty
 * argument, because e.g. "subtype/" with no argument matches no
 * destination either. Unknown routes fall back to the settings root.
 *
 * Pure Kotlin, no Compose or Android dependency, so it is unit-testable.
 */
object SettingsRoutes {
    private val exactRoutes = setOf(
        SettingsDestination.Settings,
        SettingsDestination.About,
        SettingsDestination.TextCorrection,
        SettingsDestination.Preferences,
        SettingsDestination.Toolbar,
        SettingsDestination.GestureTyping,
        SettingsDestination.DataGathering,
        SettingsDestination.DataReview,
        SettingsDestination.Advanced,
        SettingsDestination.Debug,
        SettingsDestination.Appearance,
        SettingsDestination.PersonalDictionaries,
        SettingsDestination.Languages,
        SettingsDestination.Layouts,
        SettingsDestination.Dictionaries,
        SettingsDestination.VoiceModels,
    )

    private val prefixRoutes = listOf(
        SettingsDestination.Colors,
        SettingsDestination.ColorsNight,
        SettingsDestination.PersonalDictionary,
        SettingsDestination.Subtype,
    )

    fun isKnown(route: String): Boolean =
        route in exactRoutes || prefixRoutes.any { route.startsWith(it) && route.length > it.length }
}
