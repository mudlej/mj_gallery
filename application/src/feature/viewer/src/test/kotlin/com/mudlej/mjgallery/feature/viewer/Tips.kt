package com.mudlej.mjgallery.feature.viewer

import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal class Tips(initial: AppPreferences = AppPreferences()) : PreferenceStore {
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
