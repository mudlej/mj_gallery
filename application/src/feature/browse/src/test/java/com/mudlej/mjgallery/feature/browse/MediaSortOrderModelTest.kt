package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.PreferenceFailureCode
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MediaSortOrderModelTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    @Test
    fun `a choice is shown only once the store reports it`() {
        val store = FakeStore()
        val model = MediaSortOrderModel(MediaSortSurface.ALBUM_CONTENT, store, AppPreferences())
        assertEquals(MediaSortField.DATE_TAKEN to TimelineDirection.NEWEST_FIRST, model.order.value)

        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        assertEquals(listOf(MediaSortField.NAME to TimelineDirection.NEWEST_FIRST), store.writes)
        assertEquals(MediaSortField.DATE_TAKEN to TimelineDirection.NEWEST_FIRST, model.order.value)

        store.state.value = PreferenceLoadState.Ready(AppPreferences(albumContentSortField = MediaSortField.NAME))
        assertEquals(MediaSortField.NAME to TimelineDirection.NEWEST_FIRST, model.order.value)

        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        assertEquals(1, store.writes.size)
        model.viewModelScope.cancel()
    }

    @Test
    fun `an order chosen before the field is stored keeps the new field`() {
        val store = FakeStore()
        val model = MediaSortOrderModel(MediaSortSurface.ALBUM_CONTENT, store, AppPreferences())

        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        model.select(null, TimelineDirection.OLDEST_FIRST)
        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        model.select(MediaSortField.DATE_TAKEN, TimelineDirection.NEWEST_FIRST)

        assertEquals(listOf(
            MediaSortField.NAME to TimelineDirection.NEWEST_FIRST,
            MediaSortField.NAME to TimelineDirection.OLDEST_FIRST,
            MediaSortField.DATE_TAKEN to TimelineDirection.NEWEST_FIRST,
        ), store.writes)
        model.viewModelScope.cancel()
    }

    @Test
    fun `an older failed write keeps the same field chosen again later`() {
        val written = List(4) { CompletableDeferred<Boolean>() }
        val store = FakeStore(written = written)
        val model = MediaSortOrderModel(MediaSortSurface.ALBUM_CONTENT, store, AppPreferences())

        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        model.select(MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST)
        model.select(MediaSortField.NAME, TimelineDirection.NEWEST_FIRST)
        written.first().complete(false)
        model.select(null, TimelineDirection.OLDEST_FIRST)
        written.forEach { it.complete(true) }

        assertEquals(4, store.writes.size)
        assertEquals(MediaSortField.NAME to TimelineDirection.OLDEST_FIRST, store.writes.last())
        model.viewModelScope.cancel()
    }

    @Test
    fun `a failed write reports a failure and keeps the shown order`() {
        val store = FakeStore(failing = true)
        val model = MediaSortOrderModel(MediaSortSurface.TIMELINE, store,
            AppPreferences(timelineSortDirection = TimelineDirection.OLDEST_FIRST))
        val failures = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Main).launch { failures += model.writeFailed.first() }

        model.select(MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST)

        assertEquals(1, failures.size)
        assertEquals(MediaSortField.DATE_TAKEN to TimelineDirection.OLDEST_FIRST, model.order.value)
        collector.cancel()
        model.viewModelScope.cancel()
    }

    private class FakeStore(
        private val failing: Boolean = false,
        private val written: List<CompletableDeferred<Boolean>> = emptyList(),
    ) : PreferenceStore {
        override val state = MutableStateFlow<PreferenceLoadState>(PreferenceLoadState.Loading)
        val writes = mutableListOf<Pair<MediaSortField, TimelineDirection>>()

        override suspend fun updateSort(surface: MediaSortSurface, field: MediaSortField, direction: TimelineDirection):
            Either<PreferenceUpdateFailure, Unit> {
            writes += field to direction
            val failed = written.getOrNull(writes.lastIndex)?.await()?.not() ?: failing
            return if (failed) PreferenceUpdateFailure(PreferenceFailureCode.WRITE_REJECTED,
                requireNotNull(DiagnosticId.create("sort-write").getOrNull())).left() else Unit.right()
        }

        override suspend fun updateNavigation(selectedRoot: RootDestination, secondaryRoutes: List<SecondaryRouteDescriptor>) =
            Unit.right()
        override suspend fun updateLocale(locale: AppLocale) = Unit.right()
        override suspend fun updateTheme(theme: AppTheme) = Unit.right()
        override suspend fun updatePalette(palette: AppPalette) = Unit.right()
        override suspend fun updateTimelineGridColumns(profile: TimelineGridProfile, choice: TimelineGridColumnChoice) = Unit.right()
        override suspend fun updateMediaGridDensity(surface: MediaGridSurface, profile: TimelineGridProfile, density: MediaGridDensity) =
            Unit.right()
        override suspend fun updateAlbumsLayout(layout: CollectionLayout) = Unit.right()
        override suspend fun updateFoldersLayout(layout: CollectionLayout) = Unit.right()
        override suspend fun updateTrashSort(field: com.mudlej.mjgallery.domain.media.TrashSortField, direction: TimelineDirection) =
            Unit.right()
        override suspend fun updateNavigationAnimations(enabled: Boolean) = Unit.right()
        override suspend fun updateShareChoice(choice: com.mudlej.mjgallery.preferences.ShareChoice?) = Unit.right()
        override suspend fun updateCleanSharedVideos(enabled: Boolean) = Unit.right()
        override suspend fun updateToggle(toggle: com.mudlej.mjgallery.preferences.AppToggle, enabled: Boolean) = Unit.right()
        override suspend fun updateChoice(choice: com.mudlej.mjgallery.preferences.AppChoice, value: Enum<*>) = Unit.right()
        override suspend fun updateConfirmTrash(enabled: Boolean) = Unit.right()
        override suspend fun recordHideTipShown() = Unit.right()
        override suspend fun disableHideTip() = Unit.right()
    }
}
