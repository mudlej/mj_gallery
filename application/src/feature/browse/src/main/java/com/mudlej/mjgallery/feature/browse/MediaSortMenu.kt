package com.mudlej.mjgallery.feature.browse

import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import arrow.core.Either
import com.mudlej.mjgallery.design.MjChoice
import com.mudlej.mjgallery.design.MjChoiceGroup
import com.mudlej.mjgallery.design.MjChoiceMenu
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.TIMELINE_SORT_FIELDS
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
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
            MjChoiceGroup(null, listOf(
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

@Composable
internal fun rememberMediaSortControl(
    surface: MediaSortSurface,
    initial: AppPreferences,
    store: PreferenceStore,
    snackbar: SnackbarHostState,
): MediaSortControl {
    val scope = rememberCoroutineScope()
    val writes = remember { Mutex() }
    val writeFailed = stringResource(R.string.browse_preference_update_failed)
    val order by produceState(initial.sortField(surface) to initial.sortDirection(surface), store, surface) {
        store.state.collect { loaded ->
            (loaded as? PreferenceLoadState.Ready)?.preferences?.let { value = it.sortField(surface) to it.sortDirection(surface) }
        }
    }
    return remember(surface, order, store, snackbar, writeFailed) {
        MediaSortControl(order.first, order.second, surface.fields()) { field, direction ->
            if (field to direction != order) scope.launch {
                writes.withLock {
                    if (store.updateSort(surface, field, direction) is Either.Left) snackbar.showSnackbar(writeFailed)
                }
            }
        }
    }
}
