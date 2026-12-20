package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.HideTip
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaHideFeedbackTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val tile = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()), "a.jpg",
        "image/jpeg", 1, 1, 0, 0, 0, 1, 1)

    @Test
    fun `the tip has no opt out twice, then offers it, and stops after it is taken`() {
        val store = TipStore()
        val model = MediaHideViewModel(Hidden(), store)
        val tips = collect(model.tips)

        repeat(3) {
            model.hide(listOf(tile)) {}
            model.tipShown()
        }
        model.disableTip()
        model.hide(listOf(tile)) {}

        assertEquals(listOf(HideTip(false), HideTip(false), HideTip(true)), tips.values)
        assertEquals(3, store.current.hideTipShown)
        assertFalse(store.current.hideTipEnabled)
        tips.stop()
        model.viewModelScope.cancel()
    }

    @Test
    fun `an offered tip that never reaches the screen is not counted`() {
        val store = TipStore()
        val model = MediaHideViewModel(Hidden(), store)
        val tips = collect(model.tips)

        model.hide(listOf(tile)) {}
        model.hide(listOf(tile)) {}
        model.hide(listOf(tile)) {}

        assertEquals(List(3) { HideTip(false) }, tips.values)
        assertEquals(0, store.current.hideTipShown)
        tips.stop()
        model.viewModelScope.cancel()
    }

    @Test
    fun `a failed hide reports the failure and offers no tip`() {
        val model = MediaHideViewModel(Hidden(fail = true), TipStore())
        val tips = collect(model.tips)
        val failures = collect(model.hideFailed)
        var done = false

        model.hide(listOf(tile)) { done = true }

        assertFalse(done)
        assertEquals(1, failures.values.size)
        assertTrue(tips.values.isEmpty())
        tips.stop()
        failures.stop()
        model.viewModelScope.cancel()
    }

    @Test
    fun `a successful hide completes and offers the tip without a failure`() {
        val model = MediaHideViewModel(Hidden(), TipStore())
        val tips = collect(model.tips)
        val failures = collect(model.hideFailed)
        var done = false

        model.hide(listOf(tile)) { done = true }

        assertTrue(done)
        assertEquals(listOf(HideTip(false)), tips.values)
        assertTrue(failures.values.isEmpty())
        tips.stop()
        failures.stop()
        model.viewModelScope.cancel()
    }

    @Test
    fun `a hide made elsewhere and a hide that closed the viewer offer the tip too`() {
        val requests = HideTipRequests()
        val model = MediaHideViewModel(Hidden(), TipStore(AppPreferences(hideTipShown = 2)), requests)
        val tips = collect(model.tips)

        model.hidden()
        requests.request()

        assertEquals(listOf(HideTip(true), HideTip(true)), tips.values)
        tips.stop()
        model.viewModelScope.cancel()
    }

    @Test
    fun `an album hide says where the album went on success, even with the tip turned off, and only the failure otherwise`() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val hidden = Hidden()
        val model = MediaHideViewModel(hidden, TipStore(AppPreferences(hideTipEnabled = false)))
        val tips = collect(model.tips)
        val albums = collect(model.albumHidden)
        val failures = collect(model.hideFailed)
        model.hideAlbum(album)
        assertEquals(listOf(album), hidden.albums)
        assertEquals(1, albums.values.size)
        assertTrue(tips.values.isEmpty())
        assertTrue(failures.values.isEmpty())

        val failing = MediaHideViewModel(Hidden(fail = true), TipStore())
        val failedAlbums = collect(failing.albumHidden)
        val failed = collect(failing.hideFailed)
        failing.hideAlbum(album)
        assertEquals(1, failed.values.size)
        assertTrue(failedAlbums.values.isEmpty())
        listOf(tips, albums, failures, failedAlbums, failed).forEach { it.stop() }
        model.viewModelScope.cancel()
        failing.viewModelScope.cancel()
    }

    @Test
    fun `a hide hands over only the items it hid`() {
        val other = tile.copy(key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()))
        val model = MediaHideViewModel(Hidden(skipped = setOf(other.key)), TipStore())
        var hidden: List<MediaKey>? = null
        model.hide(listOf(tile, other)) { hidden = it }
        assertEquals(listOf(tile.key), hidden)
        model.viewModelScope.cancel()
    }

    @Test
    fun `an album hide that changed nothing runs no follow up and shows no message`() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        for (changes in listOf(true, false)) {
            val model = MediaHideViewModel(Hidden(albumChanges = changes), TipStore())
            val albums = collect(model.albumHidden)
            var followed = false
            model.hideAlbum(album) { followed = true }
            assertEquals(changes, followed)
            assertEquals(if (changes) 1 else 0, albums.values.size)
            albums.stop()
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun `an album hide reports that it is working until it ends, also when it fails`() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        for (fail in listOf(false, true)) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val model = MediaHideViewModel(Hidden(fail, gate), TipStore())
            assertEquals(false, model.working.value)
            model.hideAlbum(album)
            assertEquals(true, model.working.value)
            gate.complete(Unit)
            assertEquals(false, model.working.value)
            model.viewModelScope.cancel()
        }
    }

    private class Collected<T>(val values: MutableList<T>, private val scope: CoroutineScope) {
        fun stop() = scope.cancel()
    }

    private fun <T> collect(flow: Flow<T>): Collected<T> {
        val scope = CoroutineScope(Dispatchers.Main)
        val values = mutableListOf<T>()
        scope.launch { flow.collect { values += it } }
        return Collected(values, scope)
    }

    private class Hidden(
        private val fail: Boolean = false,
        private val gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null,
        private val skipped: Set<MediaKey> = emptySet(),
        private val albumChanges: Boolean = true,
    ) : HiddenMedia {
        val albums = mutableListOf<AlbumId>()
        override suspend fun hide(keys: Collection<MediaKey>): Int = hideChanged(keys).size
        override suspend fun hideChanged(keys: Collection<MediaKey>): List<MediaKey> =
            if (fail) throw SQLiteException("busy") else keys.filterNot { it in skipped }
        override suspend fun unhide(keys: Collection<MediaKey>): Int = keys.size
        override suspend fun hideAlbum(album: AlbumId): Int = 0
        override suspend fun hideAlbumChanged(album: AlbumId): Boolean {
            gate?.await()
            if (fail) throw SQLiteException("busy")
            albums += album
            return albumChanges
        }
        override suspend fun unhideAlbum(album: AlbumId): Int = 0
        override suspend fun prune(): Int = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = flowOf()
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> = flowOf()
    }

    private class TipStore(initial: AppPreferences = AppPreferences()) : PreferenceStore {
        private val preferences = MutableStateFlow(initial)
        val current get() = preferences.value
        override val state: Flow<PreferenceLoadState> = preferences.map { PreferenceLoadState.Ready(it) }

        override suspend fun recordHideTipShown(): Either<PreferenceUpdateFailure, Unit> {
            preferences.value = current.copy(hideTipShown = current.hideTipShown + 1)
            return Unit.right()
        }

        override suspend fun disableHideTip(): Either<PreferenceUpdateFailure, Unit> {
            preferences.value = current.copy(hideTipEnabled = false)
            return Unit.right()
        }

        override suspend fun updateShareChoice(choice: com.mudlej.mjgallery.preferences.ShareChoice?) = Unit.right()
        override suspend fun updateCleanSharedVideos(enabled: Boolean) = Unit.right()
        override suspend fun updateToggle(toggle: com.mudlej.mjgallery.preferences.AppToggle, enabled: Boolean) = Unit.right()
        override suspend fun updateChoice(choice: com.mudlej.mjgallery.preferences.AppChoice, value: Enum<*>) = Unit.right()
        override suspend fun updateConfirmTrash(enabled: Boolean) = Unit.right()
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
        override suspend fun updateSort(surface: MediaSortSurface, field: MediaSortField, direction: TimelineDirection) =
            Unit.right()
        override suspend fun updateTrashSort(field: com.mudlej.mjgallery.domain.media.TrashSortField, direction: TimelineDirection) =
            Unit.right()
        override suspend fun updateNavigationAnimations(enabled: Boolean) = Unit.right()
    }
}
