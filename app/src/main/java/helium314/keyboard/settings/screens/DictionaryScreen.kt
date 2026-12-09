// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.result.ActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Badge
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.chinese.UserDictionary
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Links
import helium314.keyboard.latin.common.LocaleUtils
import helium314.keyboard.latin.common.LocaleUtils.localizedDisplayName
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import helium314.keyboard.latin.dictionary.getDictionaryLocales
import helium314.keyboard.latin.utils.IntentUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.htmlToAnnotated
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.withHtmlLink
import helium314.keyboard.settings.SearchScreen
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.DictionaryDialog
import helium314.keyboard.settings.dictionaryFilePicker
import helium314.keyboard.settings.initPreview
import helium314.keyboard.latin.utils.previewDark
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun DictionaryScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    // v1.0.4 opt: the directory scan below (cache dirs + assets list + a
    // per-locale listFiles) used to run on every recomposition — typing in the
    // search box, switching tabs or filters, any snackbar — even though the
    // directories only change when a dictionary is imported or deleted. Cache
    // the scan and recompute only when dictsVersion bumps (import confirmed
    // via dictionaryFilePicker, or the per-locale dialog dismissed after a
    // possible delete/import). Enabled subtypes cannot change while this
    // screen is open, so the sort inputs are stable within one composition.
    var dictsVersion by remember { mutableStateOf(0) }
    val dictionaryLocales = remember(dictsVersion) {
        val enabledLanguages = SubtypeSettings.getEnabledSubtypes(true).map { it.locale().language }
        val cachedDictFolders = DictionaryInfoUtils.getCacheDirectories(ctx).map { it.name }
        val comparer = compareBy<Locale>({ it.language !in enabledLanguages }, { it.toLanguageTag() !in cachedDictFolders }, { it.displayName })
        listOf<Locale?>(null) + getDictionaryLocales(ctx).sortedWith(comparer)
    }
    var selectedLocale: Locale? by remember { mutableStateOf(null) }
    var showAddDictDialog by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    // M3E (v1.0.2, S26): filter the system-dictionary list (all / system / user).
    // A locale counts as "system" when an internal dictionary exists, and as
    // "user" when a user-imported dictionary file exists for it. The add-new
    // row (null locale) is always shown.
    var dictFilter by rememberSaveable { mutableStateOf(0) } // 0 all, 1 system, 2 user
    // Same cache: one scan per locale, reused by the filter and every row
    // (DictionaryLocaleRow used to rescan its own locale on every
    // recomposition, including LazyColumn scrolls).
    val localeDicts = remember(dictionaryLocales, dictsVersion) {
        dictionaryLocales.associateWith { loc ->
            loc?.let { getUserAndInternalDictionaries(ctx, it) }
        }
    }
    fun filterLocales(locales: List<Locale?>) = when (dictFilter) {
        1 -> locales.filter { it == null || localeDicts[it]?.second == true }
        2 -> locales.filter { it == null || localeDicts[it]?.first?.isNotEmpty() == true }
        else -> locales
    }
    // M3E (v1.0.2, S25): badge with the number of user-dictionary entries
    // on the user tab; hidden when the dictionary is empty.
    var userDictCount by remember { mutableStateOf(UserDictionary.get(ctx).count()) }
    // M3E (v1.0.2, S21): import failures surface here as a Snackbar with a
    // retry action instead of failing silently.
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val retryMsg = stringResource(R.string.retry)
    // v1.0.2 CI fix: a local val cannot be referenced inside its own
    // initializer lambda, so the launcher is published through a holder.
    val dictPickerHolder = remember { mutableStateOf<ManagedActivityResultLauncher<Intent, ActivityResult>?>(null) }
    val dictPicker = dictionaryFilePicker(
        selectedLocale,
        onDictChanged = { dictsVersion++ },
        onImportError = { errorRes ->
            scope.launch {
                val result = snackbarHostState.showSnackbar(ctx.getString(errorRes), actionLabel = retryMsg)
                if (result == SnackbarResult.ActionPerformed) {
                    val intent = IntentUtils.getResolvableTypeIntent(ctx, "*/*")
                        .setAction(Intent.ACTION_OPEN_DOCUMENT)
                    dictPickerHolder.value?.launch(intent)
                }
            }
        }
    )
    SideEffect { dictPickerHolder.value = dictPicker }
    Box(Modifier.fillMaxSize()) {
        SearchScreen(
            onClickBack = onClickBack,
            title = { Text(stringResource(R.string.dictionary_settings_category)) },
            filteredItems = { term ->
                val base = filterLocales(dictionaryLocales)
                if (term.isBlank()) base
                else base.filter { loc ->
                    loc != null
                    && loc.localizedDisplayName(ctx.resources).replace("(", "")
                        .splitOnWhitespace().any { it.startsWith(term, true) }
                }
            },
            itemContent = { locale ->
                DictionaryLocaleRow(
                    locale,
                    localeDicts[locale],
                    onAddDict = { showAddDictDialog = true },
                    onSelect = { selectedLocale = it }
                )
            },
            content = {
                Column(Modifier.fillMaxSize()) {
                    // M3E (v1.0.4, S29): TabRow is @Deprecated in 1.5.0; SecondaryTabRow
                    // is its replacement. Its defaults differ (secondaryContainerColor /
                    // secondaryContentColor vs TabRow's primary*), so both colours are
                    // passed explicitly to keep the exact v1.0.3 look. Indicator and
                    // divider stay the defaults (SecondaryIndicator with animated
                    // tabIndicatorOffset, HorizontalDivider).
                    SecondaryTabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = TabRowDefaults.primaryContainerColor,
                        contentColor = TabRowDefaults.primaryContentColor,
                    ) {
                        Tab(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            text = { Text(stringResource(R.string.dictionary_tab_system)) }
                        )
                        Tab(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(stringResource(R.string.dictionary_tab_user))
                                    if (userDictCount > 0) Badge { Text(userDictCount.toString()) }
                                }
                            }
                        )
                    }
                    if (selectedTab == 0) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = dictFilter == 0,
                                onClick = { dictFilter = 0 },
                                label = { Text(stringResource(R.string.user_dict_filter_all)) }
                            )
                            FilterChip(
                                selected = dictFilter == 1,
                                onClick = { dictFilter = 1 },
                                label = { Text(stringResource(R.string.dictionary_tab_system)) }
                            )
                            FilterChip(
                                selected = dictFilter == 2,
                                onClick = { dictFilter = 2 },
                                label = { Text(stringResource(R.string.dictionary_tab_user)) }
                            )
                        }
                        LazyColumn(Modifier.weight(1f)) {
                            items(filterLocales(dictionaryLocales)) { locale ->
                                DictionaryLocaleRow(
                                    locale,
                                    localeDicts[locale],
                                    onAddDict = { showAddDictDialog = true },
                                    onSelect = { selectedLocale = it }
                                )
                            }
                        }
                    } else {
                        UserDictionaryScreen(onEntriesChanged = { userDictCount = it })
                    }
                }
            },
            groupedItems = true,
        )
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }
    if (showAddDictDialog) {
        ConfirmationDialog(
            onDismissRequest = { showAddDictDialog = false },
            onConfirmed = {
                val intent = IntentUtils.getResolvableTypeIntent(ctx, "*/*")
                    .setAction(Intent.ACTION_OPEN_DOCUMENT)
                dictPicker.launch(intent)
            },
            title = { Text(stringResource(R.string.add_new_dictionary_title)) },
            content = {
                val link = stringResource(R.string.dictionary_link_text).withHtmlLink(Links.DICTIONARY_URL)
                val addDictString = stringResource(R.string.add_dictionary, link)
                Text(addDictString.htmlToAnnotated())
            }
        )
    }
    if (selectedLocale != null) {
        DictionaryDialog(
            // A dictionary may have been deleted or imported inside the
            // dialog; rescan once on dismiss (see dictsVersion above).
            onDismissRequest = { selectedLocale = null; dictsVersion++ },
            locale = selectedLocale!!
        )
    }
}

@Composable
private fun DictionaryLocaleRow(
    locale: Locale?,
    // Precomputed by the caller (see localeDicts): the row used to rescan
    // its own locale directory on every recomposition.
    dictInfo: Pair<List<File>, Boolean>?,
    onAddDict: () -> Unit,
    onSelect: (Locale) -> Unit,
) {
    if (locale == null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .clickable { onAddDict() }
                .padding(vertical = 4.dp, horizontal = 16.dp)
                .fillMaxWidth()
        ) {
            Text(
                stringResource(R.string.add_new_dictionary_title),
            )
            Icon(painterResource(R.drawable.ic_plus), stringResource(R.string.add_new_dictionary_title))
        }
    } else {
        Column(
            Modifier
                .clickable { onSelect(locale) }
                .padding(vertical = 6.dp, horizontal = 16.dp)
                .fillMaxWidth()
        ) {
            val (dicts, hasInternal) = dictInfo ?: (emptyList<File>() to false)
            val types = dicts.mapTo(mutableListOf()) { it.name.substringBefore("_${DictionaryInfoUtils.USER_DICTIONARY_SUFFIX}") }
            if (hasInternal && !types.contains(Dictionary.TYPE_MAIN))
                types.add(0, stringResource(R.string.internal_dictionary_summary))
            Text(locale.localizedDisplayName(LocalResources.current))
            Text(
                types.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** @return list of user dictionary files and whether an internal dictionary exists */
fun getUserAndInternalDictionaries(context: Context, locale: Locale): Pair<List<File>, Boolean> {
    val userDicts = mutableListOf<File>()
    var hasInternalDict = false
    val userLocaleDir = DictionaryInfoUtils.getCacheDirectoryForLocale(locale, context)?.let { File(it) }
    if (userLocaleDir?.exists() == true && userLocaleDir.isDirectory) {
        userLocaleDir.listFiles()?.forEach {
            if (it.name.endsWith(DictionaryInfoUtils.USER_DICTIONARY_SUFFIX))
                userDicts.add(it)
            else if (it.name.startsWith(DictionaryInfoUtils.MAIN_DICT_PREFIX))
                hasInternalDict = true
        }
    }
    if (hasInternalDict)
        return userDicts to true
    val internalDicts = DictionaryInfoUtils.getAssetsDictionaryList(context) ?: return userDicts to false
    val best = LocaleUtils.getBestMatch(locale, internalDicts.toList()) {
        DictionaryInfoUtils.extractLocaleFromAssetsDictionaryFile(it)
    }
    return userDicts to (best != null)
}

@Preview
@Composable
private fun Preview() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            DictionaryScreen { }
        }
    }
}
