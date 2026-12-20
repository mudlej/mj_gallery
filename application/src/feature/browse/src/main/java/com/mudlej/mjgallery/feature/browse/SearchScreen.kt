package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.text.NumberFormat
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement

internal data class SearchCallbacks(
    val onQuery: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onPlaced: (Long) -> Unit = {},
    val onTerminalPlaced: (Long) -> Unit = {},
    val onAnchor: (TimelinePosition?, Int) -> Unit = { _, _ -> },
    val onToggle: (SearchSection) -> Unit = {},
    val onOpenAlbum: (AlbumId) -> Unit = {},
    val onOpenFolder: (FolderId) -> Unit = {},
    val onRequestAccess: () -> Unit = {},
    val onOpenFavorites: (() -> Unit)? = null,
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SearchScreen(
    presentation: SearchPresentation,
    items: LazyPagingItems<MediaTile>,
    selection: MediaSelectionState,
    preview: TimelinePreview,
    coverPreview: TimelinePreview,
    callbacks: SearchCallbacks,
    selectionBar: @Composable () -> Unit,
    density: (TimelineGridProfile) -> MediaGridDensity = { MediaGridDensity.AUTOMATIC },
    permissionRequired: Boolean = false,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    modifier: Modifier = Modifier,
    favoritesCount: Int = 0,
) {
    val snapshot = presentation.snapshot
    val limited = snapshot?.limitedAccess == true
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(presentation.query, TextRange(presentation.query.length)))
    }
    val edit: (TextFieldValue) -> Unit = { value ->
        val next = if (value.text.length > SEARCH_QUERY_LIMIT) TextFieldValue(value.text.take(SEARCH_QUERY_LIMIT),
            TextRange(SEARCH_QUERY_LIMIT)) else value
        val changed = next.text != field.text
        field = next
        if (changed) callbacks.onQuery(next.text)
    }
    MjRegionAwareRootLayout(layoutRegions = layoutRegions, ready = false,
        modifier = modifier.semantics { testTagsAsResourceId = true },
        header = {
            Column {
                if (selection.active) selectionBar()
                else SearchBar(field, edit, limited, callbacks)
                if (limited) Text(stringResource(R.string.browse_trash_access_limited),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                SearchResultAnnouncement(presentation)
            }
        }) { _, _, _, regionModifier ->
        val mediaFailed = snapshot != null && snapshot.count > 0 && items.loadState.refresh is LoadState.Error
        val terminal = permissionRequired || presentation.failed || !presentation.started || presentation.noMatch
        val typing = presentation.query.trim() != presentation.activeQuery
        TrashTerminalLayout(presentation.generation, terminal, callbacks.onTerminalPlaced, regionModifier) { bodyModifier ->
            when {
                permissionRequired -> MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, callbacks.onRequestAccess, bodyModifier)
                presentation.failed -> MjErrorState(stringResource(R.string.browse_search_unavailable), callbacks.onRetry,
                    bodyModifier)
                !presentation.started -> {
                    val openFavorites = callbacks.onOpenFavorites
                    if (openFavorites != null && favoritesCount > 0) Column(bodyModifier) {
                        SearchFavoritesChip(openFavorites)
                        MjEmptyState(stringResource(R.string.browse_search_start_title),
                            stringResource(R.string.browse_search_start_message), Modifier.weight(1f))
                    } else MjEmptyState(stringResource(R.string.browse_search_start_title),
                        stringResource(R.string.browse_search_start_message), bodyModifier)
                }
                presentation.waiting || presentation.noMatch && typing ->
                    MjLoadingState(stringResource(com.mudlej.mjgallery.design.R.string.design_loading_title), bodyModifier, title = null)
                presentation.noMatch -> MjEmptyState(stringResource(R.string.browse_empty_search_title),
                    stringResource(R.string.browse_empty_search_message), bodyModifier)
                else -> SearchGrid(presentation, items, preview, coverPreview, density, mediaFailed, callbacks, bodyModifier)
            }
        }
    }
}

@Composable
private fun SearchBar(field: TextFieldValue, onEdit: (TextFieldValue) -> Unit, limited: Boolean, callbacks: SearchCallbacks) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (opened) return@LaunchedEffect
        opened = true
        if (field.text.isEmpty()) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MjTopAppBarIconButton(MjIconGlyph.BACK, stringResource(R.string.browse_hidden_back), callbacks.onBack,
            Modifier.testTag("library-search-back"))
        TextField(field, onEdit, placeholder = { Text(stringResource(R.string.browse_search_field_hint), maxLines = 1) },
            singleLine = true, modifier = Modifier.weight(1f).focusRequester(focus).testTag("library-search"),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                callbacks.onSubmit()
                keyboard?.hide()
                focusManager.clearFocus()
            }),
            trailingIcon = if (field.text.isEmpty()) null else {
                { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_clear_search),
                    { onEdit(TextFieldValue()); focus.requestFocus() }, Modifier.testTag("library-search-clear")) }
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ))
        if (limited) MjTopAppBarIconButton(MjIconGlyph.MANAGE_ACCESS, stringResource(R.string.browse_albums_change_access),
            callbacks.onRequestAccess)
    }
}

@Composable
private fun SearchResultAnnouncement(presentation: SearchPresentation) {
    var announced by rememberSaveable { mutableStateOf<Int?>(null) }
    var announcedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(presentation.activeQuery, presentation.settled) {
        if (!presentation.settled || announcedQuery == presentation.activeQuery) return@LaunchedEffect
        announcedQuery = presentation.activeQuery
        announced = presentation.resultCount
    }
    val count = announced ?: return
    val message = pluralStringResource(R.plurals.browse_search_result_count, count,
        NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(count))
    Box(Modifier.size(1.dp).testTag("library-search-count").semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = message
    })
}

@Composable
private fun SearchFavoritesChip(onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text(stringResource(R.string.browse_favorites)) },
        leadingIcon = { Icon(Icons.Rounded.Favorite, null, Modifier.size(AssistChipDefaults.IconSize)) },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("search-favorites"))
}

@Composable
internal fun SearchOpenButton(onClick: () -> Unit) {
    MjTopAppBarIconButton(MjIconGlyph.SEARCH, stringResource(R.string.browse_search), onClick, Modifier.testTag("library-search-open"))
}
