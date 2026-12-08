// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import helium314.keyboard.latin.utils.Haptics
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity

@Composable
fun CheckboxPreference(
    setting: Setting,
    default: Boolean,
    enabled: Boolean = true,
    disabledDescription: String? = null,
    onCheckedChange: (Boolean) -> Unit = { },
) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0)
        Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
    var value = prefs.getBoolean(setting.key, default)
    fun checked(newValue: Boolean) {
        if (!enabled) return
        value = newValue
        prefs.edit { putBoolean(setting.key, newValue) }
        Haptics.tick()
        onCheckedChange(newValue)
    }
    Preference(
        name = setting.title,
        onClick = { checked(!value) },
        description = if (enabled) setting.description else disabledDescription ?: setting.description
    ) {
        Checkbox(
            checked = value,
            onCheckedChange = { checked(it) },
            enabled = enabled,
        )
    }
}
