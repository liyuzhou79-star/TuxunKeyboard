// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package helium314.keyboard.settings.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.dictionary.getDictionaryLocales
import helium314.keyboard.latin.utils.CloseIcon
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.NextScreenIcon
import helium314.keyboard.latin.voice.VoiceModelDownload
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.initPreview
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SettingsGroup
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.settings.screens.gesturedata.END_DATE_EPOCH_MILLIS
import helium314.keyboard.settings.screens.gesturedata.TWO_WEEKS_IN_MILLIS

// M3E (2026-12-09): big title header + grouped cards (SettingsGroup), LazyColumn
// scrolls to the bottom, long text wraps. Every row: left icon + title + subtitle
// + right arrow (NextScreenIcon); rows press-scale 0.97 (see Preference).
@Composable
fun MainSettingsScreen(
    onClickAbout: () -> Unit,
    onClickTextCorrection: () -> Unit,
    onClickPreferences: () -> Unit,
    onClickToolbar: () -> Unit,
    onClickGestureTyping: () -> Unit,
    onClickDataGathering: () -> Unit,
    onClickAdvanced: () -> Unit,
    onClickAppearance: () -> Unit,
    onClickLanguage: () -> Unit,
    onClickLayouts: () -> Unit,
    onClickDictionaries: () -> Unit,
    onClickVoiceModels: () -> Unit,
    onClickBack: () -> Unit,
) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.ime_settings),
        settings = emptyList(),
    ) {
        val ctx = LocalContext.current
        remember { helium314.keyboard.latin.utils.SystemSubtypes.pull(ctx) } // fork: Android manages the enabled languages
        val enabledSubtypes = SubtypeSettings.getEnabledSubtypes(true)
        // M3E (v1.0.2, S14): voice model preparation progress while the
        // built-in model is being copied from assets (first mic tap).
        val voiceProgress by VoiceModelDownload.progress.collectAsState()
        val progress = voiceProgress
        Box(Modifier.fillMaxSize()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.english_ime_name),
                                style = MaterialTheme.typography.titleLargeEmphasized,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = stringResource(R.string.app_slogan),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_group_language),
                        rows = listOf(
                            {
                                Preference(
                                    name = stringResource(R.string.language_and_layouts_title),
                                    description = enabledSubtypes.joinToString(", ") { it.displayName() },
                                    onClick = onClickLanguage,
                                    icon = R.drawable.ic_settings_languages
                                ) { NextScreenIcon() }
                            },
                            {
                                // fork: languages are enabled in Android's keyboard settings, like for the stock keyboard
                                Preference(
                                    name = stringResource(R.string.system_languages_title),
                                    description = stringResource(R.string.system_languages_summary),
                                    onClick = { helium314.keyboard.latin.utils.SystemSubtypes.openSystemSettings(ctx) },
                                    icon = R.drawable.ic_settings_languages
                                )
                            },
                        ),
                    )
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_group_keyboard),
                        rows = listOfNotNull(
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_preferences),
                                    onClick = onClickPreferences,
                                    icon = R.drawable.ic_settings_preferences
                                ) { NextScreenIcon() }
                            },
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_appearance),
                                    onClick = onClickAppearance,
                                    icon = R.drawable.ic_settings_appearance
                                ) { NextScreenIcon() }
                            },
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_toolbar),
                                    onClick = onClickToolbar,
                                    icon = R.drawable.ic_settings_toolbar
                                ) { NextScreenIcon() }
                            },
                            {
                                // 鯨魚鍵盤 v1.0.8: Google voice input is gone; the mic key now
                                // opens the built-in offline voice input (Paraformer small,
                                // bundled since v1.0.8). This row opens the VoiceModel
                                // screen (built-in model + download center); tapping it
                                // never starts a download by itself.
                                // M3E (v1.0.2, S14): while a preparation runs, the row
                                // below shows the wavy progress + percentage + cancel.
                                Preference(
                                    name = stringResource(R.string.voice),
                                    description = stringResource(R.string.voice_input_offline_summary),
                                    onClick = onClickVoiceModels,
                                    icon = R.drawable.sym_keyboard_voice_rounded
                                ) { NextScreenIcon() }
                            },
                            if (progress != null) ({
                                Preference(
                                    name = stringResource(R.string.voice_model_preparing),
                                    description = "${(progress * 100).toInt()}%",
                                    onClick = { },
                                    icon = R.drawable.sym_keyboard_voice_rounded
                                ) {
                                    LinearWavyProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.width(120.dp)
                                    )
                                    IconButton(onClick = { VoiceModelDownload.cancel() }) {
                                        CloseIcon(android.R.string.cancel)
                                    }
                                }
                            }) else null,
                            if (JniUtils.sHaveGestureLib) ({
                                Preference(
                                    name = stringResource(R.string.settings_screen_gesture),
                                    onClick = onClickGestureTyping,
                                    icon = R.drawable.ic_settings_gesture
                                ) { NextScreenIcon() }
                            }) else null,
                            // we don't even show the menu if data gathering phase ended more than 2 weeks ago
                            if (JniUtils.sHaveGestureLib && System.currentTimeMillis() < END_DATE_EPOCH_MILLIS + TWO_WEEKS_IN_MILLIS) ({
                                Preference(
                                    name = stringResource(R.string.gesture_data_screen),
                                    onClick = onClickDataGathering,
                                    icon = R.drawable.ic_settings_gesture
                                ) { NextScreenIcon() }
                            }) else null,
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_correction),
                                    onClick = onClickTextCorrection,
                                    icon = R.drawable.ic_settings_correction
                                ) { NextScreenIcon() }
                            },
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_secondary_layouts),
                                    onClick = onClickLayouts,
                                    icon = R.drawable.ic_settings_layout
                                ) { NextScreenIcon() }
                            },
                            {
                                Preference(
                                    name = stringResource(R.string.dictionary_settings_category),
                                    onClick = onClickDictionaries,
                                    icon = R.drawable.ic_dictionary
                                ) {
                                    // M3E (v1.0.1, S25): badge with the number of
                                    // installed dictionaries (locales with a dictionary)
                                    val dictCount = remember { getDictionaryLocales(ctx).size }
                                    if (dictCount > 0) Badge { Text(dictCount.toString()) }
                                    NextScreenIcon()
                                }
                            },
                        ),
                    )
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_group_more),
                        rows = listOf(
                            {
                                // 鯨魚鍵盤 v1.0.0: Emoji settings (Emoji Kitchen downloads + Apple-style emoji
                                // downloads) removed — the entry, its screen and its nav route are gone, so no
                                // button can reach the gstatic / Signal downloads anymore. The download code
                                // itself is kept, unused, so it can be brought back later.
                                Preference(
                                    name = stringResource(R.string.settings_screen_advanced),
                                    onClick = onClickAdvanced,
                                    icon = R.drawable.ic_settings_advanced
                                ) { NextScreenIcon() }
                            },
                            {
                                Preference(
                                    name = stringResource(R.string.settings_screen_about),
                                    onClick = onClickAbout,
                                    icon = R.drawable.ic_settings_about
                                ) { NextScreenIcon() }
                            },
                        ),
                    )
                }
            }
        }
        }
    }
}

@Preview
@Composable
private fun PreviewScreen() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            MainSettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
    }
}
