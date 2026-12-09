// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import helium314.keyboard.latin.R

/**
 * Strings that are only reached through Resources.getIdentifier() with names
 * built at runtime, so the resource shrinker cannot see the reference:
 * key labels (TextKeyData), layout names (LayoutPickerDialog), theme names
 * (ColorThemePickerDialog), keyboard style names (AppearanceScreen), popup-key
 * groups (ReorderSwitchPreference), toolbar modes (ToolbarScreen) and the bare
 * toolbar-key names (ToolbarUtils, ToolbarKeysCustomizer, ReorderSwitchPreference).
 *
 * Why this file exists (v1.0.3 opt): res/values/keep.xml was supposed to
 * protect exactly this set, but the v1.0.2 APK shipped without 74 of them —
 * AGP 9.1.1 runs R8 optimized resource shrinking, which does not read the
 * keep rules from res/values/ (the documented location is res/raw/, see
 * res/raw/keep.xml, which carries the same list). The UI fell back to raw
 * names wherever a string was missing (getStringResourceOrName returns the
 * raw name when the id is 0; key labels show the raw label name). This holder
 * is the backstop: every name is referenced as R.string here, so the
 * shrinker keeps it — and a typo or a removed string fails the build loudly
 * instead of silently dropping a string from the APK. The class is kept by
 * proguard-rules.pro; the array itself is never read at runtime.
 *
 * Regenerate from res/values/strings.xml when a new label_/layout_/theme_name_/
 * style_name_/popup_keys_/toolbar_mode_ string is added, or when a ToolbarKey
 * entry is added: every name in those families plus every ToolbarKey name
 * (lowercased) belongs in this list.
 */
object DynamicResourceKeep {
    // Referenced only to keep the resources; never read at runtime.
    @JvmField
    val IDS: IntArray = intArrayOf(
        R.string.label_bin,
        R.string.label_delete_key,
        R.string.label_done_key,
        R.string.label_enter_key,
        R.string.label_go_key,
        R.string.label_language_switch_key,
        R.string.label_next_key,
        R.string.label_pause_key,
        R.string.label_previous_key,
        R.string.label_resize_onehanded_key,
        R.string.label_search_key,
        R.string.label_send_key,
        R.string.label_shift_key,
        R.string.label_shift_key_locked,
        R.string.label_shift_key_shifted,
        R.string.label_shortcut_key_disabled,
        R.string.label_space_key_for_number_layout,
        R.string.label_stop_onehanded_mode_key,
        R.string.label_switch_onehanded_key,
        R.string.label_tab_key,
        R.string.label_toolbar_key,
        R.string.label_wait_key,
        R.string.label_zwj_key,
        R.string.label_zwnj_key,
        R.string.layout_clip_bottom_row,
        R.string.layout_clip_bottom_row_with_action,
        R.string.layout_dpad,
        R.string.layout_emoji_bottom_row,
        R.string.layout_emoji_bottom_row_with_action,
        R.string.layout_error,
        R.string.layout_functional_keys,
        R.string.layout_functional_keys_khipro,
        R.string.layout_functional_keys_symbols,
        R.string.layout_functional_keys_symbols_shifted,
        R.string.layout_functional_keys_tablet,
        R.string.layout_group_dpad_phone,
        R.string.layout_group_numbers,
        R.string.layout_group_symbols,
        R.string.layout_in_use,
        R.string.layout_number,
        R.string.layout_number_row,
        R.string.layout_number_row_basic,
        R.string.layout_numpad,
        R.string.layout_numpad_landscape,
        R.string.layout_phone,
        R.string.layout_phone_symbols,
        R.string.layout_purpose_clipboard_bottom,
        R.string.layout_purpose_dpad,
        R.string.layout_purpose_emoji_bottom,
        R.string.layout_purpose_functional,
        R.string.layout_purpose_number,
        R.string.layout_purpose_number_row,
        R.string.layout_purpose_numpad,
        R.string.layout_purpose_numpad_landscape,
        R.string.layout_purpose_phone,
        R.string.layout_purpose_phone_symbols,
        R.string.layout_purpose_symbols,
        R.string.layout_purpose_symbols_shifted,
        R.string.layout_symbols,
        R.string.layout_symbols_arabic,
        R.string.layout_symbols_shifted,
        R.string.theme_name_black,
        R.string.theme_name_blue_gray,
        R.string.theme_name_brown,
        R.string.theme_name_chocolate,
        R.string.theme_name_cloudy,
        R.string.theme_name_dark,
        R.string.theme_name_darker,
        R.string.theme_name_dynamic,
        R.string.theme_name_forest,
        R.string.theme_name_holo_white,
        R.string.theme_name_indigo,
        R.string.theme_name_light,
        R.string.theme_name_ocean,
        R.string.theme_name_pink,
        R.string.theme_name_sand,
        R.string.theme_name_user,
        R.string.theme_name_violette,
        R.string.style_name_Flat,
        R.string.style_name_Rounded,
        R.string.popup_keys_language,
        R.string.popup_keys_language_priority,
        R.string.popup_keys_layout,
        R.string.popup_keys_number,
        R.string.popup_keys_symbols,
        R.string.toolbar_mode_expandable,
        R.string.toolbar_mode_hidden,
        R.string.toolbar_mode_suggestion_strip,
        R.string.toolbar_mode_toolbar_keys,
        R.string.autocorrect,
        R.string.background_gathering,
        R.string.clear_clipboard,
        R.string.clipboard,
        R.string.close_history,
        R.string.copy,
        R.string.cut,
        R.string.down,
        R.string.dpad,
        R.string.emoji,
        R.string.floating,
        R.string.full_left,
        R.string.full_right,
        R.string.incognito,
        R.string.left,
        R.string.numpad,
        R.string.one_handed,
        R.string.page_down,
        R.string.page_end,
        R.string.page_start,
        R.string.page_up,
        R.string.paste,
        R.string.redo,
        R.string.right,
        R.string.select_all,
        R.string.select_word,
        R.string.settings,
        R.string.split,
        R.string.undo,
        R.string.up,
        R.string.voice,
        R.string.word_left,
        R.string.word_right
    )
}
