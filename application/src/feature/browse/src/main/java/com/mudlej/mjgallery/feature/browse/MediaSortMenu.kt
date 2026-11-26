package com.mudlej.mjgallery.feature.browse

import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import arrow.core.Either
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjChoice
import com.mudlej.mjgallery.design.MjChoiceGroup
import com.mudlej.mjgallery.design.MjChoiceMenu
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.TIMELINE_SORT_FIELDS
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MediaSortControl(
    val field: MediaSortField,
    val direction: TimelineDirection,
    val fields: List<MediaSortField> = listOf(MediaSortField.DATE_TAKEN),
    val onChanged: (MediaSortField, TimelineDirection) -> Unit,
)

@Composable
internal fun MediaSortMenu(control: MediaSortControl, modifier: Modifier = Modifier) {
    val (first, second) = directionLabels(control.field)
    MjChoiceMenu(
        glyph = MjIconGlyph.SORT,
        contentDescription = stringResource(R.string.browse_sort),
        groups = listOf(
            MjChoiceGroup(stringResource(R.string.browse_sort_by), control.fields.map { field ->
                MjChoice(stringResource(field.label()), control.field == field) {
                    if (field != control.field) control.onChanged(field, TimelineDirection.NEWEST_FIRST)
                }
            }),
            MjChoiceGroup(stringResource(R.string.browse_sort_order), listOf(
                MjChoice(stringResource(first), control.direction == TimelineDirection.NEWEST_FIRST) {
                    control.onChanged(control.field, TimelineDirection.NEWEST_FIRST)
                },
                MjChoice(stringResource(second), control.direction == TimelineDirection.OLDEST_FIRST) {
                    control.onChanged(control.field, TimelineDirection.OLDEST_FIRST)
                },
            )),
        ),
        modifier = modifier,
    )
}

@StringRes
private fun MediaSortField.label(): Int = when (this) {
    MediaSortField.DATE_TAKEN -> R.string.browse_sort_date_taken
    MediaSortField.DATE_ADDED -> R.string.browse_sort_date_added
    MediaSortField.NAME -> R.string.browse_sort_name
    MediaSortField.SIZE -> R.string.browse_sort_size
}

private fun directionLabels(field: MediaSortField): Pair<Int, Int> = when (field) {
    MediaSortField.DATE_TAKEN, MediaSortField.DATE_ADDED -> R.string.browse_sort_newest_first to R.string.browse_sort_oldest_first
    MediaSortField.NAME -> R.string.browse_sort_a_to_z to R.string.browse_sort_z_to_a
    MediaSortField.SIZE -> R.string.browse_sort_largest_first to R.string.browse_sort_smallest_first
}

internal fun MediaSortSurface.fields(): List<MediaSortField> = when (this) {
    MediaSortSurface.TIMELINE -> TIMELINE_SORT_FIELDS
    MediaSortSurface.ALBUM_CONTENT -> MediaSortField.entries
}

internal class MediaSortOrderModel(
    private val surface: MediaSortSurface,
    private val store: PreferenceStore,
    initial: AppPreferences,
) : ViewModel() {
    private val mutableOrder = MutableStateFlow(initial.sortField(surface) to initial.sortDirection(surface))
    val order: StateFlow<Pair<MediaSortField, TimelineDirection>> = mutableOrder.asStateFlow()
    private val failures = Channel<Unit>(Channel.CONFLATED)
    val writeFailed: Flow<Unit> = failures.receiveAsFlow()
    private val writes = Mutex()

    init {
        viewModelScope.launch {
            store.state.collect { loaded ->
                (loaded as? PreferenceLoadState.Ready)?.preferences?.let { mutableOrder.value = it.sortField(surface) to it.sortDirection(surface) }
            }
        }
    }

    fun select(field: MediaSortField, direction: TimelineDirection) {
        if (field to direction == order.value) return
        viewModelScope.launch {
            writes.withLock { if (store.updateSort(surface, field, direction) is Either.Left) failures.trySend(Unit) }
        }
    }
}

@Composable
internal fun rememberMediaSortControl(
    surface: MediaSortSurface,
    initial: AppPreferences,
    store: PreferenceStore,
    snackbar: SnackbarHostState,
): MediaSortControl {
    val model: MediaSortOrderModel = viewModel(key = "mj.sort.${surface.name}") { MediaSortOrderModel(surface, store, initial) }
    val writeFailed = stringResource(R.string.browse_preference_update_failed)
    LaunchedEffect(model, snackbar, writeFailed) { model.writeFailed.collect { snackbar.show(writeFailed, MessageLength.MEDIUM) } }
    val order by model.order.collectAsState()
    return remember(surface, order, model) { MediaSortControl(order.first, order.second, surface.fields(), model::select) }
}
