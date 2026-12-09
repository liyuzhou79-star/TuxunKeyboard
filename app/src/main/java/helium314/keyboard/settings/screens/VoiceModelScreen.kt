// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package helium314.keyboard.settings.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import helium314.keyboard.latin.R
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.utils.CloseIcon
import helium314.keyboard.latin.voice.OfflineVoiceInput
import helium314.keyboard.latin.voice.VoiceModelDownloader
import helium314.keyboard.latin.voice.VoiceModels
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SettingsGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// M3E (v1.0.8): the voice model download center. Big title + grouped cards
// (SettingsGroup), LazyColumn scrolls to the bottom, long text wraps.
// Every row: left icon + title + subtitle; the trailing slot holds the
// RadioButton (select, installed models only), the download / retry button,
// the wavy progress + cancel, or the delete button — never a dead control:
// a model that is not installed cannot be selected, a download that failed
// can be retried (resumes), a download in flight can be cancelled.
@Composable
fun VoiceModelScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val downloadStates by VoiceModelDownloader.states.collectAsState()
    // installed / active are plain file + prefs reads; recompute when a
    // download finishes, a model is deleted, or the selection changes.
    var modelsVersion by remember { mutableIntStateOf(0) }
    val installed = remember(downloadStates, modelsVersion) {
        VoiceModels.ALL.associateWith { VoiceModels.isInstalled(ctx, it) }
    }
    val activeId = remember(downloadStates, modelsVersion) { VoiceModels.getActiveId(ctx) }
    var deleteTarget by remember { mutableStateOf<VoiceModels.Descriptor?>(null) }
    // M3E (v1.0.9, S19): the model a download was requested for; set by the
    // row / Download button, cleared by either dialog button.
    var downloadTarget by remember { mutableStateOf<VoiceModels.Descriptor?>(null) }
    val switchedMsg = stringResource(R.string.voice_model_switched)
    val deletedMsg = stringResource(R.string.voice_model_deleted)
    // 鯨魚鍵盤 v1.0.25-6: 麥克風權限預授——在這裡授好一次，麥克風鍵就不再
    // 經過 VoicePermissionActivity／系統對話框，鍵盤不會退下、錄音列直接
    // 在輸入法窗口裡出現。沒授權時點麥克風鍵仍走對話框（輸入法本來就不能
    // 自己彈權限框），那是唯一一次；授好後就不再有。
    var micGranted by remember {
        mutableStateOf(PermissionsUtil.checkAllPermissionsGranted(ctx, Manifest.permission.RECORD_AUDIO))
    }
    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            micGranted = granted
        }

    fun nameRes(descriptor: VoiceModels.Descriptor) = when (descriptor.id) {
        VoiceModels.BUILTIN_ID -> R.string.voice_model_builtin_name
        VoiceModels.STREAMING_PARAFORMER_ID -> R.string.voice_model_streaming_paraformer_name
        else -> R.string.voice_model_zipformer_name
    }
    fun summaryRes(descriptor: VoiceModels.Descriptor) = when (descriptor.id) {
        VoiceModels.BUILTIN_ID -> R.string.voice_model_builtin_summary
        VoiceModels.STREAMING_PARAFORMER_ID -> R.string.voice_model_streaming_paraformer_summary
        else -> R.string.voice_model_zipformer_summary
    }

    fun selectModel(descriptor: VoiceModels.Descriptor) {
        if (installed[descriptor] != true) return
        VoiceModels.setActiveId(ctx, descriptor.id)
        OfflineVoiceInput.releaseEngine()
        modelsVersion++
        scope.launch { snackbarHostState.showSnackbar(switchedMsg) }
    }

    fun startDownload(descriptor: VoiceModels.Descriptor) {
        if (VoiceModelDownloader.isRunning(descriptor.id)) return
        // v1.0.9-opt: the download runs on the downloader's application-owned
        // scope, not this screen's composition scope — leaving the screen (or
        // rotating the phone) no longer kills it. The completion callback
        // runs on the main thread but the screen may be gone by then, so it
        // touches screen state only while this scope is still active; if the
        // user comes back, the installed model is simply there to tap.
        VoiceModelDownloader.launchDownload(ctx.applicationContext, descriptor) { ok ->
            if (!scope.isActive) return@launchDownload
            modelsVersion++
            if (ok) selectModel(descriptor)
        }
    }

    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.voice_models_title),
        settings = emptyList(),
    ) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item {
                        SettingsGroup(
                            title = stringResource(R.string.voice_mic_permission_title),
                            rows = listOf(
                                {
                                    Preference(
                                        name = stringResource(R.string.voice_mic_permission_title),
                                        description = stringResource(
                                            if (micGranted) R.string.voice_mic_permission_granted
                                            else R.string.voice_mic_permission_not_granted
                                        ),
                                        onClick = {
                                            if (!micGranted)
                                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        },
                                        icon = R.drawable.sym_keyboard_voice_rounded,
                                    ) {
                                        if (!micGranted) {
                                            Button(
                                                onClick = {
                                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                },
                                                shapes = ButtonDefaults.shapes(),
                                            ) {
                                                Text(stringResource(R.string.voice_mic_permission_grant))
                                            }
                                        }
                                    }
                                },
                            ),
                        )
                    }
                    item {
                        SettingsGroup(
                            title = stringResource(R.string.voice_model_group_builtin),
                            rows = listOf(
                                {
                                    val descriptor = VoiceModels.BUILTIN
                                    Preference(
                                        name = stringResource(nameRes(descriptor)),
                                        description = stringResource(summaryRes(descriptor)),
                                        onClick = { selectModel(descriptor) },
                                        icon = R.drawable.sym_keyboard_voice_rounded,
                                    ) {
                                        if (activeId == descriptor.id) {
                                            Text(
                                                text = stringResource(R.string.voice_model_active),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        RadioButton(
                                            selected = activeId == descriptor.id,
                                            onClick = { selectModel(descriptor) },
                                        )
                                    }
                                },
                            ),
                        )
                    }
                    item {
                        SettingsGroup(
                            title = stringResource(R.string.voice_model_group_downloadable),
                            rows = listOf(
                                VoiceModels.STREAMING_PARAFORMER,
                                VoiceModels.STREAMING_ZIPFORMER,
                            ).map { descriptor ->
                                {
                                    val dlState = downloadStates[descriptor.id]
                                        ?: VoiceModelDownloader.DownloadState()
                                    val isInstalled = installed[descriptor] == true
                                    val isDownloading = dlState.status == VoiceModelDownloader.Status.DOWNLOADING
                                        || dlState.status == VoiceModelDownloader.Status.VERIFYING
                                    val statusText = when {
                                        isDownloading && dlState.status == VoiceModelDownloader.Status.VERIFYING ->
                                            stringResource(R.string.voice_model_verifying)
                                        isDownloading ->
                                            "${stringResource(R.string.voice_model_downloading)} ${((dlState.progress ?: 0f) * 100).toInt()}%"
                                        dlState.status == VoiceModelDownloader.Status.FAILED ->
                                            stringResource(R.string.voice_model_download_failed)
                                        dlState.status == VoiceModelDownloader.Status.CANCELLED ->
                                            stringResource(R.string.voice_model_download_cancelled)
                                        isInstalled -> stringResource(R.string.voice_model_downloaded)
                                        else -> null
                                    }
                                    val description = listOfNotNull(
                                        stringResource(summaryRes(descriptor)),
                                        statusText,
                                    ).joinToString("\n")
                                    Preference(
                                        name = stringResource(nameRes(descriptor)),
                                        description = description,
                                        onClick = {
                                            if (isInstalled) selectModel(descriptor)
                                            // M3E (v1.0.9, S19): a download starts only
                                            // after the confirmation dialog, never
                                            // directly from the row tap.
                                            else if (!isDownloading) downloadTarget = descriptor
                                        },
                                        icon = R.drawable.sym_keyboard_voice_rounded,
                                    ) {
                                        when {
                                            isDownloading -> {
                                                LinearWavyProgressIndicator(
                                                    progress = { dlState.progress ?: 0f },
                                                    modifier = Modifier.width(96.dp),
                                                )
                                                IconButton(onClick = { VoiceModelDownloader.cancel(descriptor.id) }) {
                                                    CloseIcon(android.R.string.cancel)
                                                }
                                            }
                                            isInstalled -> {
                                                if (activeId == descriptor.id) {
                                                    Text(
                                                        text = stringResource(R.string.voice_model_active),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                                RadioButton(
                                                    selected = activeId == descriptor.id,
                                                    onClick = { selectModel(descriptor) },
                                                )
                                                TextButton(onClick = { deleteTarget = descriptor }) {
                                                    Text(stringResource(R.string.voice_model_delete))
                                                }
                                            }
                                            else -> {
                                                Button(
                                                    // M3E (v1.0.9, S19): opens the download
                                                    // confirmation dialog; the download itself
                                                    // starts only from its confirm button.
                                                    onClick = { downloadTarget = descriptor },
                                                    shapes = ButtonDefaults.shapes(),
                                                ) {
                                                    Text(
                                                        if (dlState.status == VoiceModelDownloader.Status.FAILED
                                                            || dlState.status == VoiceModelDownloader.Status.CANCELLED
                                                        ) stringResource(R.string.retry)
                                                        else stringResource(R.string.voice_model_download)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    }
                    item {
                        SettingsGroup(
                            title = stringResource(R.string.voice_model_group_about),
                            rows = listOf(
                                {
                                    Preference(
                                        name = stringResource(R.string.voice_model_about_privacy),
                                        onClick = { },
                                        icon = R.drawable.ic_settings_about,
                                    )
                                },
                                {
                                    Preference(
                                        name = stringResource(R.string.voice_model_about_paraformer),
                                        onClick = { },
                                        icon = R.drawable.ic_settings_about,
                                    )
                                },
                                {
                                    Preference(
                                        name = stringResource(R.string.voice_model_about_zipformer),
                                        onClick = { },
                                        icon = R.drawable.ic_settings_about,
                                    )
                                },
                            ),
                        )
                    }
                }
            }
            SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
    val target = deleteTarget
    if (target != null) {
        ConfirmationDialog(
            onDismissRequest = { deleteTarget = null },
            onConfirmed = {
                deleteTarget = null
                scope.launch(Dispatchers.IO) {
                    VoiceModelDownloader.delete(ctx.applicationContext, target)
                    OfflineVoiceInput.releaseEngine()
                    withContext(Dispatchers.Main) {
                        modelsVersion++
                        snackbarHostState.showSnackbar(deletedMsg)
                    }
                }
            },
            title = { Text(stringResource(R.string.voice_model_delete_title)) },
            content = { Text(stringResource(R.string.voice_model_delete_message)) },
            confirmButtonText = stringResource(R.string.voice_model_delete),
        )
    }
    // M3E (v1.0.9, S19): the fourth S19 confirmation dialog — confirm before
    // downloading a model. A download is ~226 MB / ~26 MB and used to start
    // on one tap with no confirmation. Per S19 this is the one dialog that
    // cannot be dismissed by tapping outside or pressing back; only the
    // Cancel / Download buttons close it. The size comes from the row
    // summary shown in the dialog, so no second number is computed here.
    val dTarget = downloadTarget
    if (dTarget != null) {
        ConfirmationDialog(
            onDismissRequest = { downloadTarget = null },
            onConfirmed = {
                downloadTarget = null
                startDownload(dTarget)
            },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.voice_model_download_title)) },
            content = {
                Text(
                    stringResource(summaryRes(dTarget)) + "\n\n"
                        + stringResource(R.string.voice_model_download_message)
                )
            },
            confirmButtonText = stringResource(R.string.voice_model_download),
        )
    }
}
