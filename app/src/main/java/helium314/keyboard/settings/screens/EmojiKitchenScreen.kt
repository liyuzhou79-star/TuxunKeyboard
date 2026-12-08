// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.keyboard.emoji.SignalEmojiDownloader
import helium314.keyboard.keyboard.emoji.SignalEmojiImages
import helium314.keyboard.keyboard.emoji.kitchen.EmojiKitchenDownloadJob
import helium314.keyboard.keyboard.emoji.kitchen.EmojiKitchenStore
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** fork: emoji style (Signal's Apple-style artwork) and Emoji Kitchen offline images. */
@Composable
fun EmojiKitchenScreen(onClickBack: () -> Unit) {
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.emoji_settings_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                PreferenceCategory(stringResource(R.string.emoji_style_category))
                EmojiStyleSection()
                PreferenceCategory(stringResource(R.string.emoji_kitchen))
                KitchenSection()
            }
        }
    }
}

@Composable
private fun EmojiStyleSection() {
    val ctx = LocalContext.current
    val state by SignalEmojiDownloader.state.collectAsState()
    var stats by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    LaunchedEffect(state) { stats = withContext(Dispatchers.IO) { SignalEmojiImages.stats(ctx) } }
    val installed = (stats?.first ?: 0) > 0

    when (val s = state) {
        is SignalEmojiDownloader.State.Running -> {
            Preference(
                name = stringResource(R.string.signal_emoji_downloading),
                description = stringResource(R.string.signal_emoji_downloading_summary),
                onClick = { SignalEmojiDownloader.cancel() },
            )
            Progress(if (s.total == 0) null else s.done.toFloat() / s.total)
        }
        else -> {
            Preference(
                name = stringResource(if (installed) R.string.signal_emoji_installed else R.string.signal_emoji_download),
                description = when {
                    s is SignalEmojiDownloader.State.Failed -> stringResource(R.string.signal_emoji_failed, s.message)
                    installed -> stringResource(R.string.signal_emoji_installed_summary, stats!!.first,
                        Formatter.formatShortFileSize(ctx, stats!!.second))
                    else -> stringResource(R.string.signal_emoji_download_summary)
                },
                onClick = { SignalEmojiDownloader.start(ctx) },
            )
            if (installed)
                Preference(
                    name = stringResource(R.string.signal_emoji_remove),
                    description = stringResource(R.string.signal_emoji_remove_summary),
                    onClick = {
                        Thread { SignalEmojiImages.remove(ctx) }.apply { start(); join() }
                        stats = 0 to 0L
                    },
                )
        }
    }
}

@Composable
private fun KitchenSection() {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var scheduled by remember { mutableStateOf(EmojiKitchenDownloadJob.isScheduled(ctx)) }
    val progress by EmojiKitchenDownloadJob.progress.collectAsState()
    LaunchedEffect(refresh) {
        while (true) {
            withContext(Dispatchers.IO) {
                total = EmojiKitchenStore.index(ctx).latestComboCount
                if (progress == null) stats = EmojiKitchenStore.stats(ctx) // walking all files is slow, skip while downloading
            }
            scheduled = EmojiKitchenDownloadJob.isScheduled(ctx)
            delay(5000)
        }
    }

    val p = progress
    val s = stats
    Preference(
        name = stringResource(R.string.emoji_kitchen_status),
        description = when {
            p != null -> stringResource(R.string.emoji_kitchen_progress_value, p.first, p.second)
            s == null -> "…"
            else -> stringResource(R.string.emoji_kitchen_status_value, s.first, total, Formatter.formatShortFileSize(ctx, s.second))
        },
        onClick = { refresh++ },
    )
    when {
        p != null -> Progress(if (p.second == 0) null else p.first.toFloat() / p.second)
        s != null && total > 0 -> Progress(s.first.toFloat() / total)
    }
    if (scheduled)
        Preference(
            name = stringResource(R.string.emoji_kitchen_stop_download),
            description = stringResource(if (p != null) R.string.emoji_kitchen_download_running else R.string.emoji_kitchen_download_waiting),
            onClick = { EmojiKitchenDownloadJob.cancel(ctx); scheduled = false },
        )
    else
        Preference(
            name = stringResource(R.string.emoji_kitchen_download_all),
            description = stringResource(R.string.emoji_kitchen_download_all_summary),
            onClick = { EmojiKitchenDownloadJob.schedule(ctx); scheduled = true },
        )
    Preference(
        name = stringResource(R.string.emoji_kitchen_delete),
        onClick = {
            EmojiKitchenDownloadJob.cancel(ctx)
            scheduled = false
            Thread { EmojiKitchenStore.deleteAll(ctx) }.apply { start(); join() }
            refresh++
        },
    )
    Preference(
        name = stringResource(R.string.emoji_kitchen_about),
        description = stringResource(R.string.emoji_kitchen_about_summary),
        onClick = { },
    )
}

/** A progress bar below a preference, indeterminate if [fraction] is null. */
@Composable
private fun Progress(fraction: Float?) {
    val modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
    if (fraction == null) LinearProgressIndicator(modifier = modifier)
    else LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = modifier)
}

