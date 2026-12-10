// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.chinese.PinyinEngine
import helium314.keyboard.latin.chinese.UserDictionary
import helium314.keyboard.latin.utils.Haptics
import kotlinx.coroutines.launch

/**
 * User dictionary page (v1.0.1): add a custom word with its pinyin, filter the list,
 * swipe left to delete (with undo). Words are stored on-device only.
 * Shown as the second tab of the dictionary settings page.
 *
 * M3E (v1.0.2, S20): long-pressing an entry opens a bottom sheet with
 * edit / delete. [onEntriesChanged] reports the entry count so the
 * dictionary page tab badge stays in sync.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserDictionaryScreen(
    onEntriesChanged: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val dict = remember { UserDictionary.get(ctx) }
    var entries by remember { mutableStateOf(dict.entries()) }
    var filter by rememberSaveable { mutableStateOf(0) } // 0 all, 1 auto-learned, 2 by hand
    var wordText by rememberSaveable { mutableStateOf("") }
    var pinyinText by rememberSaveable { mutableStateOf("") }
    var pinyinError by remember { mutableStateOf(false) }
    // entry being edited via the bottom sheet (null while adding a new word)
    var editingEntry by remember { mutableStateOf<UserDictionary.Entry?>(null) }
    var sheetEntry by remember { mutableStateOf<UserDictionary.Entry?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val addedMsg = stringResource(R.string.user_dict_added)
    val removedMsg = stringResource(R.string.user_dict_removed)
    val undoMsg = stringResource(R.string.user_dict_undo)
    val existsMsg = stringResource(R.string.user_dict_word_exists)

    fun refresh() {
        entries = dict.entries()
        onEntriesChanged(dict.count())
    }

    fun addWord() {
        if (PinyinEngine.parsePinyinKey(pinyinText) == null) {
            pinyinError = true
            return
        }
        val editing = editingEntry
        if (editing != null) {
            // replace the old entry; if the new word is taken, put it back
            dict.remove(editing.word)
            if (!dict.add(wordText.trim(), pinyinText, true)) {
                dict.addEntry(editing)
                scope.launch { snackbarHostState.showSnackbar(existsMsg) }
                return
            }
        } else if (!dict.add(wordText.trim(), pinyinText, true)) {
            scope.launch { snackbarHostState.showSnackbar(existsMsg) }
            return
        }
        editingEntry = null
        wordText = ""
        pinyinText = ""
        refresh()
        scope.launch { snackbarHostState.showSnackbar(addedMsg) }
    }

    fun deleteEntry(entry: UserDictionary.Entry) {
        dict.remove(entry.word) ?: return
        refresh()
        scope.launch {
            val result = snackbarHostState.showSnackbar(removedMsg, actionLabel = undoMsg)
            if (result == SnackbarResult.ActionPerformed) {
                dict.addEntry(entry)
                refresh()
            }
        }
    }

    val shown = when (filter) {
        1 -> entries.filter { !it.manual }
        2 -> entries.filter { it.manual }
        else -> entries
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = wordText,
                    onValueChange = { wordText = it },
                    label = { Text(stringResource(R.string.user_dict_word_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pinyinText,
                    onValueChange = { pinyinText = it; pinyinError = false },
                    label = { Text(stringResource(R.string.user_dict_pinyin_hint)) },
                    singleLine = true,
                    isError = pinyinError,
                    supportingText = {
                        if (pinyinError) Text(stringResource(R.string.user_dict_pinyin_error))
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = ::addWord,
                    shapes = ButtonDefaults.shapes(),
                    enabled = wordText.isNotBlank() && pinyinText.isNotBlank(),
                ) { Text(stringResource(if (editingEntry != null) R.string.save else R.string.user_dict_add)) }
            }
            Row(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = filter == 0,
                    onClick = { filter = 0 },
                    label = { Text(stringResource(R.string.user_dict_filter_all)) }
                )
                FilterChip(
                    selected = filter == 1,
                    onClick = { filter = 1 },
                    label = { Text(stringResource(R.string.user_dict_filter_auto)) }
                )
                FilterChip(
                    selected = filter == 2,
                    onClick = { filter = 2 },
                    label = { Text(stringResource(R.string.user_dict_filter_manual)) }
                )
            }
            Text(
                stringResource(R.string.user_dict_count, entries.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            )
            if (shown.isEmpty()) {
                Text(
                    stringResource(R.string.user_dict_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.word }) { entry ->
                        val positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold
                        val dismissState = remember { SwipeToDismissBoxState(initialValue = SwipeToDismissBoxValue.Settled, positionalThreshold = positionalThreshold) }
                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = false,
                            onDismiss = { deleteEntry(entry) },
                            backgroundContent = {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.errorContainer),
                                    contentAlignment = Alignment.CenterEnd
                                ) {
                                    // M3E (v1.0.3, S31): the delete icon uses
                                    // onErrorContainer, not the default content color.
                                    Icon(
                                        painterResource(R.drawable.ic_bin),
                                        stringResource(R.string.delete),
                                        Modifier.padding(end = 16.dp),
                                        tint = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            },
                            content = {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = { },
                                            onLongClick = {
                                                Haptics.heavyClick()
                                                sheetEntry = entry
                                            },
                                        )
                                        .padding(vertical = 10.dp, horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.word, style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "${entry.key} · ${stringResource(if (entry.manual) R.string.user_dict_manual else R.string.user_dict_auto)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
        // M3E (v1.0.2, S20): long-press action sheet (edit / delete).
        // Slides in from the bottom; swipe down or tap outside to close.
        if (sheetEntry != null) {
            val entry = sheetEntry!!
            ModalBottomSheet(
                onDismissRequest = { sheetEntry = null },
                sheetState = rememberModalBottomSheetState(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(entry.word, style = MaterialTheme.typography.titleLargeEmphasized)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                wordText = entry.word
                                pinyinText = entry.key
                                editingEntry = entry
                                sheetEntry = null
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(painterResource(R.drawable.ic_edit), null)
                        Text(stringResource(R.string.user_dict_edit), style = MaterialTheme.typography.bodyLarge)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                sheetEntry = null
                                deleteEntry(entry)
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_bin),
                            null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            stringResource(R.string.delete),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}
