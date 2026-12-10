// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package helium314.keyboard.settings.screens

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Links
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SpannableStringUtils
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.voice.VoiceDiagnosticLog
import helium314.keyboard.settings.IconOrImage
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SettingsGroup
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.previewDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import androidx.core.content.edit
import helium314.keyboard.latin.utils.IntentUtils
import java.util.Locale

// M3E (2026-12-09): big title header card (icon + app name + version) + grouped cards,
// LazyColumn scrolls to the bottom, long text wraps. The APP row is shown as the
// header card here; it stays in [items] so settings search still finds it.
@Composable
fun AboutScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val diagScope = rememberCoroutineScope()
    // 鯨魚鍵盤 v1.0.47: 語音診斷對話框（關於 → 偵錯 → 語音診斷）：看最後 40 行、
    // 能匯出成 txt。對話框開在 AboutScreen 裡面，不新增頁、不新增路由。
    var showVoiceDiagnostic by rememberSaveable { mutableStateOf(false) }
    var voiceDiagnosticText by remember { mutableStateOf("") }
    val diagExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        diagScope.launch(Dispatchers.IO) {
            ctx.getActivity()?.contentResolver?.openOutputStream(uri)?.use { os ->
                os.writer().use { writer ->
                    val current = File(ctx.noBackupFilesDir, VoiceDiagnosticLog.FILE_NAME)
                    val rotated = File(ctx.noBackupFilesDir, VoiceDiagnosticLog.ROTATED_FILE_NAME)
                    writer.write(VoiceDiagnosticLog.exportText(current, rotated))
                }
            }
        }
    }
    val items = listOf(
        SettingsWithoutKey.APP,
        SettingsWithoutKey.VERSION,
        SettingsWithoutKey.LICENSE,
        SettingsWithoutKey.HIDDEN_FEATURES,
        SettingsWithoutKey.GITHUB_WIKI,
        SettingsWithoutKey.COMMUNITY_LINKS,
        SettingsWithoutKey.GITHUB,
        SettingsWithoutKey.SAVE_LOG,
    )
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_about),
        settings = items
    ) {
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
                        Row(
                            Modifier.padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // bitmap copy in drawable-nodpi (never painterResource on a mipmap
                            // adaptive icon: it crashes, see DESIGN.md §6)
                            IconOrImage(R.drawable.ic_launcher, stringResource(R.string.english_ime_name), 64)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.english_ime_name),
                                    style = MaterialTheme.typography.titleLargeEmphasized,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    text = stringResource(R.string.version_text, BuildConfig.VERSION_NAME),
                                    style = MaterialTheme.typography.bodyMedium,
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
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_screen_about),
                        rows = listOf(
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.VERSION]?.Preference() },
                            {
                                // 鯨魚鍵盤 v1.0.8: attribution for the built-in voice model
                                // (FunASR Paraformer small, Apache-2.0, converted by
                                // sherpa-onnx). Static text, no dead link: the full
                                // license chain is in assets/voice-model/NOTICE.txt and
                                // on the VoiceModel screen.
                                Preference(
                                    name = stringResource(R.string.voice_model_about_row),
                                    description = stringResource(R.string.voice_model_about_row_summary),
                                    onClick = { },
                                    icon = R.drawable.sym_keyboard_voice_rounded,
                                )
                            },
                        ),
                    )
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_group_about_community),
                        rows = listOf(
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.LICENSE]?.Preference() },
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.HIDDEN_FEATURES]?.Preference() },
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.GITHUB_WIKI]?.Preference() },
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.COMMUNITY_LINKS]?.Preference() },
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.GITHUB]?.Preference() },
                        ),
                    )
                }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_group_about_debug),
                        rows = listOf(
                            { SettingsActivity.settingsContainer[SettingsWithoutKey.SAVE_LOG]?.Preference() },
                            {
                                // 鯨魚鍵盤 v1.0.47: 語音診斷——點開看最後 40 行、能匯出成 txt。
                                // 與 SAVE_LOG 同款 Preference 行，麥克風圖示，一眼看出是語音的。
                                Preference(
                                    name = stringResource(R.string.voice_diagnostic_title),
                                    description = stringResource(R.string.voice_diagnostic_summary),
                                    onClick = {
                                        diagScope.launch(Dispatchers.IO) {
                                            val current = File(ctx.noBackupFilesDir, VoiceDiagnosticLog.FILE_NAME)
                                            val rotated = File(ctx.noBackupFilesDir, VoiceDiagnosticLog.ROTATED_FILE_NAME)
                                            val text = VoiceDiagnosticLog.lastLines(current, rotated, 40)
                                            withContext(Dispatchers.Main) {
                                                voiceDiagnosticText = text.ifEmpty { ctx.getString(R.string.voice_diagnostic_empty) }
                                                showVoiceDiagnostic = true
                                            }
                                        }
                                    },
                                    icon = R.drawable.sym_keyboard_voice_rounded,
                                )
                            },
                        ),
                    )
                }
            }
        }
        // 鯨魚鍵盤 v1.0.47: 語音診斷對話框（M3E AlertDialog）：最後 40 行，唯讀、
        // 等寬字、可捲動到底、長行換行；檔是空的就顯示「還沒跑過語音」的文案。
        // 全限定名：本檔已 import android.app.AlertDialog（HIDDEN_FEATURES 用），
        // 不能再 import 同名的 material3 版。
        if (showVoiceDiagnostic) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showVoiceDiagnostic = false },
                title = { Text(stringResource(R.string.voice_diagnostic_title)) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = voiceDiagnosticText,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showVoiceDiagnostic = false
                        val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Calendar.getInstance().time)
                        val intent = IntentUtils.getResolvableTypeIntent(ctx, "text/plain")
                            .setAction(Intent.ACTION_CREATE_DOCUMENT)
                            .putExtra(
                                Intent.EXTRA_TITLE,
                                ctx.getString(R.string.english_ime_name)
                                    .replace(" ", "_") + "_voice_diagnostic_$date.txt",
                            )
                        diagExportLauncher.launch(intent)
                    }) {
                        Text(stringResource(R.string.voice_diagnostic_export))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showVoiceDiagnostic = false }) {
                        Text(stringResource(R.string.dialog_close))
                    }
                },
            )
        }
    }
}

fun createAboutSettings(context: Context) = listOf(
    Setting(context, SettingsWithoutKey.APP, R.string.english_ime_name, R.string.app_slogan) {
        Preference(
            name = it.title,
            description = it.description,
            onClick = { },
            icon = R.drawable.ic_launcher
        )
    },
    Setting(context, SettingsWithoutKey.VERSION, R.string.version) {
        var count by rememberSaveable { mutableIntStateOf(0) }
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        Preference(
            name = it.title,
            description = stringResource(R.string.version_text, BuildConfig.VERSION_NAME),
            onClick = {
                if (prefs.getBoolean(DebugSettings.PREF_SHOW_DEBUG_SETTINGS, Defaults.PREF_SHOW_DEBUG_SETTINGS) || BuildConfig.DEBUG)
                    return@Preference
                count++
                if (count < 5) return@Preference
                prefs.edit { putBoolean(DebugSettings.PREF_SHOW_DEBUG_SETTINGS, true) }
                Toast.makeText(ctx, R.string.prefs_debug_settings_enabled, Toast.LENGTH_LONG).show()
            },
            icon = R.drawable.ic_settings_about_version
        )
    },
    Setting(context, SettingsWithoutKey.LICENSE, R.string.license, R.string.gnu_gpl) {
        val ctx = LocalContext.current
        Preference(
            name = it.title,
            description = it.description,
            onClick = {
                val intent = Intent()
                intent.data = Links.LICENSE.toUri()
                intent.action = Intent.ACTION_VIEW
                ctx.startActivity(intent)
            },
            icon = R.drawable.ic_settings_about_license
        )
    },
    Setting(context, SettingsWithoutKey.HIDDEN_FEATURES, R.string.hidden_features_title, R.string.hidden_features_summary) {
        val ctx = LocalContext.current
        Preference(
            name = it.title,
            description = it.description,
            onClick = {
                // Compose dialogs are in a rather sad state. They don't understand HTML, and don't scroll without customization.
                // this should be re-done in compose, but... bah
                val link = ("<a href=\"https://developer.android.com/reference/android/content/Context#createDeviceProtectedStorageContext()\">"
                        + ctx.getString(R.string.hidden_features_text) + "</a>")
                val message = ctx.getString(R.string.hidden_features_message, link)
                val dialogMessage = SpannableStringUtils.fromHtml(message)
                val builder = AlertDialog.Builder(ctx)
                    .setIcon(R.drawable.ic_settings_about_hidden_features)
                    .setTitle(R.string.hidden_features_title)
                    .setMessage(dialogMessage)
                    .setPositiveButton(R.string.dialog_close, null)
                    .create()
                builder.show()
                (builder.findViewById<View>(android.R.id.message) as TextView).movementMethod = LinkMovementMethod.getInstance()
            },
            icon = R.drawable.ic_settings_about_hidden_features
        )
    },
    Setting(context, SettingsWithoutKey.GITHUB_WIKI, R.string.about_wiki_link, R.string.about_wiki_link_description) {
        val ctx = LocalContext.current
        Preference(
            name = it.title,
            description = it.description,
            onClick = {
                val intent = Intent()
                intent.data = Links.WIKI_URL.toUri()
                intent.action = Intent.ACTION_VIEW
                ctx.startActivity(intent)
            },
            icon = R.drawable.ic_settings_about_wiki
        )
    },
    Setting(context, SettingsWithoutKey.COMMUNITY_LINKS, R.string.about_community_links, R.string.about_community_links_description) {
        val ctx = LocalContext.current
        Preference(
            name = it.title,
            description = it.description,
            onClick = {
                val intent = Intent()
                intent.data = Links.COMMUNITY_LINKS.toUri()
                intent.action = Intent.ACTION_VIEW
                ctx.startActivity(intent)
            },
            icon = R.drawable.ic_settings_about_community
        )
     },
    Setting(context, SettingsWithoutKey.GITHUB, R.string.about_github_link) {
        val ctx = LocalContext.current
        Preference(
            name = it.title,
            description = it.description,
            onClick = {
                val intent = Intent()
                intent.data = Links.OWN_GITHUB.toUri()
                intent.action = Intent.ACTION_VIEW
                ctx.startActivity(intent)
            },
            icon = R.drawable.ic_settings_about_github
        )
    },
    Setting(context, SettingsWithoutKey.SAVE_LOG, R.string.save_log) { setting ->
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var savingLog by remember { mutableStateOf(false) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            savingLog = true
            scope.launch(Dispatchers.IO) {
                try {
                    ctx.getActivity()?.contentResolver?.openOutputStream(uri)?.use { os ->
                        os.writer().use { writer ->
                            val logcat = Runtime.getRuntime().exec("logcat -d -b all *:W").inputStream.use { it.reader().readText() }
                            val internal = Log.getLog().joinToString("\n")
                            writer.write(logcat + "\n\n" + internal)
                        }
                    }
                } finally {
                    savingLog = false
                }
            }
        }
        Preference(
            name = setting.title,
            description = setting.description,
            onClick = {
                val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Calendar.getInstance().time)
                val intent = IntentUtils.getResolvableTypeIntent(ctx, "text/plain")
                    .setAction(Intent.ACTION_CREATE_DOCUMENT)
                    .putExtra(
                        Intent.EXTRA_TITLE,
                        ctx.getString(R.string.english_ime_name)
                            .replace(" ", "_") + "_log_$date.txt"
                    )
                launcher.launch(intent)
            },
            icon = R.drawable.ic_settings_about_log
        ) {
            // M3E busy state: morphing LoadingIndicator while the log is written
            if (savingLog) LoadingIndicator(modifier = Modifier.size(20.dp))
        }
    },
)

@Preview
@Composable
private fun Preview() {
    SettingsActivity.settingsContainer = SettingsContainer(LocalContext.current)
    Theme(previewDark) {
        Surface {
            AboutScreen {  }
        }
    }
}
