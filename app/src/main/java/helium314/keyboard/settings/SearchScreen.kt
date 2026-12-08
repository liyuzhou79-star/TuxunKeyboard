// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.BackButton
import helium314.keyboard.latin.utils.CloseIcon
import helium314.keyboard.latin.utils.SearchIcon
import helium314.keyboard.settings.preferences.SettingsGroup

@Composable
fun SearchSettingsScreen(
    onClickBack: () -> Unit,
    title: String,
    settings: List<Any?>,
    content: @Composable (ColumnScope.() -> Unit)? = null // overrides settings if not null
) {
    SearchScreen(
        onClickBack = onClickBack,
        title = { Text(title) },
        content = {
            if (content != null) content()
            else {
                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                ) { innerPadding ->
                    // M3E (v1.0.1): settings render as grouped cards (SettingsGroup).
                    // Each Int header starts a new group; rows before the first
                    // header form a group without a title. Conditional (null)
                    // rows and keys missing from the container are dropped, so
                    // a group never renders an empty card.
                    val groups = ArrayList<Pair<Int?, ArrayList<Setting>>>()
                    var current: Pair<Int?, ArrayList<Setting>>? = null
                    settings.forEach { item ->
                        when (item) {
                            is Int -> {
                                current = item to ArrayList()
                                groups.add(current!!)
                            }
                            is String -> {
                                val setting = SettingsActivity.settingsContainer[item]
                                if (setting != null) {
                                    if (current == null) {
                                        current = null to ArrayList()
                                        groups.add(current!!)
                                    }
                                    current!!.second.add(setting)
                                }
                            }
                            // null (conditional row) or anything else: skip
                        }
                    }
                    Column(
                        Modifier.verticalScroll(rememberScrollState())
                            .then(Modifier.padding(innerPadding))
                            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        groups.filter { it.second.isNotEmpty() }.forEach { (titleRes, groupSettings) ->
                            SettingsGroup(
                                title = titleRes?.let { stringResource(it) },
                                rows = groupSettings.map { setting -> { setting.Preference() } },
                            )
                        }
                    }
                    // lazyColumn has janky scroll for a while (not sure why compose gets smoother after a while)
                    // maybe related to unnecessary recompositions? but even for just displaying text it's there
                    // didn't manage to improve things with @Immutable list wrapper and other lazy list hints
                    // so for now: just use "normal" Column
                    //  even though it takes up to ~50% longer to load it's much better UX
                    //  and the missing appear animations could be added
    //                LazyColumn {
    //                    items(prefs.filterNotNull(), key = { it }) {
    //                        Box(Modifier.animateItem()) {
    //                            if (it is Int)
    //                                PreferenceCategory(stringResource(it))
    //                            else
    //                                SettingsActivity.settingsContainer[it]!!.Preference()
    //                        }
    //                    }
    //                }
                }
            }
        },
        filteredItems = { SettingsActivity.settingsContainer.filter(it) },
        itemContent = { it.Preference() }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T: Any?> SearchScreen(
    onClickBack: () -> Unit,
    title: @Composable () -> Unit,
    filteredItems: (String) -> List<T>,
    itemContent: @Composable (T) -> Unit,
    icon: @Composable (() -> Unit)? = null,
    menu: List<Pair<String, () -> Unit>>? = null,
    // M3E (v1.0.1): list pages (languages, dictionaries, colors, ...) render
    // their rows as one grouped card instead of a flat list.
    // NOTE: groupedItems must stay BEFORE the content lambda parameter —
    // a trailing lambda always binds to the LAST parameter, so putting a
    // Boolean after content silently re-binds call sites' trailing lambdas.
    groupedItems: Boolean = false,
    content: @Composable (ColumnScope.() -> Unit)? = null,
) {
    // query and searchActive should have the same remember or rememberSaveable
    // saveable survives orientation changes and switching between screens, but shows the
    // keyboard in unexpected situations such as going back from another screen, which is rather annoying
    var query by remember { mutableStateOf("") }
    var searchActive by remember { mutableStateOf(false) }
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    { innerPadding ->
        Column(Modifier.fillMaxSize().padding(innerPadding)) {

            fun closeSearch() {
                searchActive = false
                query = ""
            }
            BackHandler {
                if (searchActive || query.isNotEmpty()) closeSearch()
                else onClickBack()
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column {
                    TopAppBar(
                        title = title,
                        windowInsets = WindowInsets(0),
                        navigationIcon = {
                            BackButton {
                                if (searchActive || query.isNotEmpty()) closeSearch()
                                else onClickBack()
                            }
                        },
                        actions = {
                            if (icon == null)
                                // M3E (v1.0.1, S22): long-press the search button for a tooltip
                                TooltipBox(
                                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                                    tooltip = { PlainTooltip { Text(stringResource(R.string.search_field_placeholder)) } },
                                    state = rememberTooltipState(),
                                ) {
                                    IconButton(onClick = {
                                        if (searchActive) closeSearch() else searchActive = true
                                    }) { SearchIcon() }
                                }
                            else
                                icon()
                            if (menu != null)
                                Box {
                                    var showMenu by remember { mutableStateOf(false) }
                                    IconButton(
                                        onClick = { showMenu = true }
                                    ) { Icon(painterResource(R.drawable.ic_arrow_left), "menu", Modifier.rotate(-90f)) }
                                    DropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false }
                                    ) {
                                        menu.forEach {
                                            DropdownMenuItem(
                                                text = { Text(it.first) },
                                                onClick = { showMenu = false; it.second() }
                                            )
                                        }
                                    }
                                }
                        },
                    )
                    // M3E (v1.0.2, S16): official SearchBar instead of the hand-rolled
                    // expandable TextField. It only renders while search is open
                    // (the magnifier toggles it); while active it expands over
                    // the page and shows live-filtered results, with an empty
                    // state instead of a blank screen when nothing matches.
                    if (searchActive) {
                        SearchBar(
                            query = query,
                            onQueryChange = { query = it },
                            onSearch = { searchActive = false },
                            active = true,
                            onActiveChange = { if (!it) closeSearch() },
                            placeholder = { Text(stringResource(R.string.search_field_placeholder)) },
                            leadingIcon = { SearchIcon() },
                            trailingIcon = {
                                if (query.isNotEmpty())
                                    IconButton(onClick = { query = "" }) { CloseIcon(android.R.string.cancel) }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            val results = filteredItems(query)
                            if (results.isEmpty()) {
                                Text(
                                    stringResource(R.string.search_no_results),
                                    modifier = Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                SearchResultList(results, groupedItems, itemContent, PaddingValues())
                            }
                        }
                    }
                }
            }
            if (!searchActive) {
                CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge) {
                    if (query.isBlank() && content != null) {
                        Column {
                            content()
                        }
                    } else {
                        val items = filteredItems(query)
                        Scaffold(
                            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                        ) { innerPadding ->
                            if (items.isEmpty()) {
                                Text(
                                    stringResource(R.string.search_no_results),
                                    modifier = Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                SearchResultList(items, groupedItems, itemContent, innerPadding)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The filtered list, shared by the SearchBar suggestions and the page below it. */
@Composable
private fun <T: Any?> SearchResultList(
    items: List<T>,
    groupedItems: Boolean,
    itemContent: @Composable (T) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        modifier = if (groupedItems) Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp)
        else Modifier,
        contentPadding = contentPadding
    ) {
        if (groupedItems) {
            item {
                SettingsGroup(
                    title = null,
                    rows = items.map { entry -> { itemContent(entry) } },
                )
            }
        } else {
            items(items) {
                itemContent(it)
            }
        }
    }
}
