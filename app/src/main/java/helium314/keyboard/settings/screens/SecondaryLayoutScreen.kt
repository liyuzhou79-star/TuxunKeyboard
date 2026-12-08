// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.LayoutType
import helium314.keyboard.latin.utils.LayoutType.Companion.displayNameId
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.NextScreenIcon
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.getStringResourceOrName
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.dialogs.LayoutPickerDialog
import helium314.keyboard.settings.initPreview
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.latin.utils.previewDark

@Composable
fun SecondaryLayoutScreen(
    onClickBack: () -> Unit,
) {
    // no main layouts in here
    // could be added later, but need to decide how to do it (showing all main layouts is too much)
    // M3E (v1.0.1): three groups — symbols / numbers / d-pad, phone & bottom rows.
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_secondary_layouts),
        settings = listOf(
            R.string.layout_group_symbols,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.SYMBOLS.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.MORE_SYMBOLS.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.FUNCTIONAL.name,
            R.string.layout_group_numbers,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.NUMBER.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.NUMBER_ROW.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.NUMPAD.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.NUMPAD_LANDSCAPE.name,
            R.string.layout_group_dpad_phone,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.DPAD.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.PHONE.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.PHONE_SYMBOLS.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.EMOJI_BOTTOM.name,
            Settings.PREF_LAYOUT_PREFIX + LayoutType.CLIPBOARD_BOTTOM.name,
        )
    )
}

fun createLayoutSettings(context: Context) = LayoutType.entries.filter { it != LayoutType.MAIN }.map { layoutType ->
    Setting(context, Settings.PREF_LAYOUT_PREFIX + layoutType, layoutType.displayNameId) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
        if ((b?.value ?: 0) < 0)
            Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val currentLayout = Settings.readDefaultLayoutName(layoutType, prefs)
        val displayName = if (LayoutUtilsCustom.isCustomLayout(currentLayout)) LayoutUtilsCustom.getDisplayName(currentLayout)
            else currentLayout.getStringResourceOrName("layout_", ctx)
        // M3E (v1.0.1): rows are entries (open the layout picker), not switches —
        // verified against the original Preference type before changing. Right
        // arrow + left icon; the subtitle shows what the layout is for when the
        // current layout name would just repeat the title, otherwise the current
        // layout name (i.e. which layout is in use).
        val purposeId = when (layoutType) {
            LayoutType.SYMBOLS -> R.string.layout_purpose_symbols
            LayoutType.MORE_SYMBOLS -> R.string.layout_purpose_symbols_shifted
            LayoutType.FUNCTIONAL -> R.string.layout_purpose_functional
            LayoutType.NUMBER -> R.string.layout_purpose_number
            LayoutType.NUMBER_ROW -> R.string.layout_purpose_number_row
            LayoutType.NUMPAD -> R.string.layout_purpose_numpad
            LayoutType.NUMPAD_LANDSCAPE -> R.string.layout_purpose_numpad_landscape
            LayoutType.DPAD -> R.string.layout_purpose_dpad
            LayoutType.PHONE -> R.string.layout_purpose_phone
            LayoutType.PHONE_SYMBOLS -> R.string.layout_purpose_phone_symbols
            LayoutType.EMOJI_BOTTOM -> R.string.layout_purpose_emoji_bottom
            LayoutType.CLIPBOARD_BOTTOM -> R.string.layout_purpose_clipboard_bottom
            LayoutType.MAIN -> null
        }
        val description = if (purposeId != null && displayName == setting.title) stringResource(purposeId)
            else displayName
        val icon = when (layoutType) {
            LayoutType.SYMBOLS, LayoutType.PHONE_SYMBOLS -> R.drawable.ic_emoji_symbols
            LayoutType.DPAD -> R.drawable.ic_dpad
            LayoutType.EMOJI_BOTTOM -> R.drawable.ic_emoji_emoticons
            LayoutType.CLIPBOARD_BOTTOM -> R.drawable.ic_clipboard_pin_rounded
            else -> R.drawable.ic_settings_layout
        }
        Preference(
            name = setting.title,
            description = description,
            onClick = { showDialog = true },
            icon = icon,
        ) { NextScreenIcon() }
        if (showDialog)
            LayoutPickerDialog(
                onDismissRequest = { showDialog = false },
                setting = setting,
                layoutType = layoutType
            )
    }
}

@Preview
@Composable
private fun Preview() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            SecondaryLayoutScreen { }
        }
    }
}
