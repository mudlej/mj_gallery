package com.mudlej.mjgallery.preferences

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class AppLocale {
    SYSTEM,
    ENGLISH,
    ARABIC,
}

@Serializable
enum class AppTheme {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
enum class AppPalette {
    DYNAMIC,
    VIOLET,
    INDIGO,
    BLUE,
    OCEAN,
    TEAL,
    FOREST,
    LIME,
    AMBER,
    ORANGE,
    RED,
    ROSE,
}

@Serializable
enum class TimelineGridProfile(val maximumColumns: Int) {
    COMPACT(maximumColumns = 5),
    EXPANDED(maximumColumns = 10),
}

@Serializable
enum class TimelineGridColumnChoice(val columns: Int?) {
    AUTOMATIC(columns = null),
    TWO(columns = 2),
    THREE(columns = 3),
    FOUR(columns = 4),
    FIVE(columns = 5),
    SIX(columns = 6),
    SEVEN(columns = 7),
    EIGHT(columns = 8),
    NINE(columns = 9),
    TEN(columns = 10),
    ;

    fun isValidFor(profile: TimelineGridProfile): Boolean =
        columns == null || columns <= profile.maximumColumns

    companion object {
        fun fixed(columns: Int): TimelineGridColumnChoice? =
            entries.firstOrNull { it.columns == columns }
    }
}

@Serializable
enum class MediaGridDensity(val columns: Int?) {
    AUTOMATIC(columns = null),
    TWO(columns = 2),
    THREE(columns = 3),
    FOUR(columns = 4),
    FIVE(columns = 5),
    SIX(columns = 6),
    SEVEN(columns = 7),
    EIGHT(columns = 8),
    NINE(columns = 9),
    TEN(columns = 10),
    ;

    companion object {
        fun fixed(columns: Int): MediaGridDensity? = entries.firstOrNull { it.columns == columns }
    }
}

enum class MediaGridSurface {
    ALBUMS,
    ALBUM_CONTENT,
    FOLDER_MEDIA,
}

val TIMELINE_SORT_FIELDS = listOf(MediaSortField.DATE_TAKEN, MediaSortField.DATE_ADDED)

enum class MediaSortSurface {
    TIMELINE,
    ALBUM_CONTENT,
}

@Serializable
enum class CollectionLayout {
    GRID,
    LIST,
}

@Serializable
enum class ShareChoice {
    ORIGINAL,
    WITHOUT_METADATA,
}

@Serializable
enum class AppToggle(val key: String, val default: Boolean) {
    VIEWER_SYSTEM_BARS("viewer_system_bars", false),
    VIDEO_KEEP_SCREEN_ON("video_keep_screen_on", true),
    ANIMATED_AUTOPLAY("animated_autoplay", true),
    ROOT_SWIPE("root_swipe", true),
    MEDIA_BADGES("media_badges", true),
    LAST_VIEWED_LABEL("last_viewed_label", true),
    ALBUM_JUMP_BACK("album_jump_back", true),
    MEMORY_VIDEOS_MUTED("memory_videos_muted", true),
}

@Serializable
enum class VideoStart { TAP, AUTOPLAY_MUTED, AUTOPLAY_SOUND }

@Serializable
enum class VideoResume { UNTIL_EXIT, RESTART, REMEMBER }

@Serializable
enum class DoubleTapZoom(val scale: Float) { X2(2f), X3(3f), X4(4f) }

@Serializable
enum class SeekStep(val seconds: Int) { S5(5), S10(10), S15(15) }

@Serializable
enum class MemoryPhotoTime(val seconds: Int) { S3(3), S5(5), S8(8) }

@Serializable
enum class StartPage(val root: RootDestination?) {
    LAST_USED(null),
    TIMELINE(RootDestination.TIMELINE),
    ALBUMS(RootDestination.ALBUMS),
    FOLDERS(RootDestination.FOLDERS),
    MEMORIES(RootDestination.MEMORIES),
}

@Serializable
enum class AppChoice(val key: String, val default: Enum<*>) {
    VIDEO_START("video_start", VideoStart.TAP),
    VIDEO_RESUME("video_resume", VideoResume.UNTIL_EXIT),
    DOUBLE_TAP_ZOOM("double_tap_zoom", DoubleTapZoom.X2),
    SEEK_STEP("seek_step", SeekStep.S5),
    MEMORY_PHOTO_TIME("memory_photo_time", MemoryPhotoTime.S5),
    START_PAGE("start_page", StartPage.LAST_USED),
    ;

    val options: List<Enum<*>> get() = default.javaClass.enumConstants!!.toList()

    fun option(name: String?): Enum<*> = options.firstOrNull { it.name == name } ?: default
}

@Serializable
data class AppPreferences(
    val selectedRoot: RootDestination = RootDestination.TIMELINE,
    val locale: AppLocale = AppLocale.SYSTEM,
    val theme: AppTheme = AppTheme.SYSTEM,
    val palette: AppPalette = AppPalette.DYNAMIC,
    val compactTimelineGridColumns: TimelineGridColumnChoice = TimelineGridColumnChoice.AUTOMATIC,
    val expandedTimelineGridColumns: TimelineGridColumnChoice = TimelineGridColumnChoice.AUTOMATIC,
    val albumsGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val expandedAlbumsGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val albumContentGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val expandedAlbumContentGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val folderMediaGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val expandedFolderMediaGridDensity: MediaGridDensity = MediaGridDensity.AUTOMATIC,
    val albumsLayout: CollectionLayout = CollectionLayout.GRID,
    val foldersLayout: CollectionLayout = CollectionLayout.LIST,
    val timelineSortDirection: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val albumContentSortDirection: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val albumContentSortField: MediaSortField = MediaSortField.DATE_TAKEN,
    val timelineSortField: MediaSortField = MediaSortField.DATE_TAKEN,
    val trashSortField: TrashSortField = TrashSortField.DATE_DELETED,
    val trashSortDirection: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val navigationAnimations: Boolean = true,
    val confirmTrash: Boolean = true,
    val shareChoice: ShareChoice? = null,
    val cleanSharedVideos: Boolean = false,
    val hideTipShown: Int = 0,
    val hideTipEnabled: Boolean = true,
    val secondaryRoutes: List<SecondaryRouteDescriptor> = emptyList(),
    val toggles: Map<AppToggle, Boolean> = emptyMap(),
    val choices: Map<AppChoice, String> = emptyMap(),
) {
    fun isOn(toggle: AppToggle): Boolean = toggles[toggle] ?: toggle.default

    fun choice(choice: AppChoice): Enum<*> = choice.option(choices[choice])

    val videoStart: VideoStart get() = choice(AppChoice.VIDEO_START) as VideoStart
    val videoResume: VideoResume get() = choice(AppChoice.VIDEO_RESUME) as VideoResume
    val doubleTapZoom: DoubleTapZoom get() = choice(AppChoice.DOUBLE_TAP_ZOOM) as DoubleTapZoom
    val seekStep: SeekStep get() = choice(AppChoice.SEEK_STEP) as SeekStep
    val memoryPhotoTime: MemoryPhotoTime get() = choice(AppChoice.MEMORY_PHOTO_TIME) as MemoryPhotoTime
    val startPage: StartPage get() = choice(AppChoice.START_PAGE) as StartPage

    fun timelineGridColumns(profile: TimelineGridProfile): TimelineGridColumnChoice = when (profile) {
        TimelineGridProfile.COMPACT -> compactTimelineGridColumns
        TimelineGridProfile.EXPANDED -> expandedTimelineGridColumns
    }

    fun mediaGridDensity(surface: MediaGridSurface, profile: TimelineGridProfile): MediaGridDensity = when (surface) {
        MediaGridSurface.ALBUMS -> if (profile == TimelineGridProfile.COMPACT) albumsGridDensity else expandedAlbumsGridDensity
        MediaGridSurface.ALBUM_CONTENT -> if (profile == TimelineGridProfile.COMPACT) albumContentGridDensity else expandedAlbumContentGridDensity
        MediaGridSurface.FOLDER_MEDIA -> if (profile == TimelineGridProfile.COMPACT) folderMediaGridDensity else expandedFolderMediaGridDensity
    }

    fun sortDirection(surface: MediaSortSurface): TimelineDirection = when (surface) {
        MediaSortSurface.TIMELINE -> timelineSortDirection
        MediaSortSurface.ALBUM_CONTENT -> albumContentSortDirection
    }

    fun sortField(surface: MediaSortSurface): MediaSortField = when (surface) {
        MediaSortSurface.TIMELINE -> timelineSortField
        MediaSortSurface.ALBUM_CONTENT -> albumContentSortField
    }
}

sealed interface PreferenceLoadState {
    data object Loading : PreferenceLoadState
    data class Ready(val preferences: AppPreferences) : PreferenceLoadState
    data class Failed(val failure: PreferenceReadFailure) : PreferenceLoadState
}

enum class PreferenceFailureCode {
    STORAGE_UNAVAILABLE,
    MALFORMED_STORED_VALUE,
    WRITE_REJECTED,
}

data class PreferenceReadFailure(
    val code: PreferenceFailureCode,
    val diagnosticId: DiagnosticId,
)

data class PreferenceUpdateFailure(
    val code: PreferenceFailureCode,
    val diagnosticId: DiagnosticId,
)

interface PreferenceStore {
    val state: Flow<PreferenceLoadState>

    suspend fun updateNavigation(
        selectedRoot: RootDestination,
        secondaryRoutes: List<SecondaryRouteDescriptor>,
    ): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit>

    suspend fun updatePalette(palette: AppPalette): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateTimelineGridColumns(
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice,
    ): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateMediaGridDensity(
        surface: MediaGridSurface,
        profile: TimelineGridProfile,
        density: MediaGridDensity,
    ): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateAlbumsLayout(layout: CollectionLayout): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateFoldersLayout(layout: CollectionLayout): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateSort(
        surface: MediaSortSurface,
        field: MediaSortField,
        direction: TimelineDirection,
    ): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateTrashSort(field: TrashSortField, direction: TimelineDirection): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateNavigationAnimations(enabled: Boolean): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateConfirmTrash(enabled: Boolean): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateShareChoice(choice: ShareChoice?): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateCleanSharedVideos(enabled: Boolean): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateToggle(toggle: AppToggle, enabled: Boolean): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateChoice(choice: AppChoice, value: Enum<*>): Either<PreferenceUpdateFailure, Unit>

    suspend fun recordHideTipShown(): Either<PreferenceUpdateFailure, Unit>

    suspend fun disableHideTip(): Either<PreferenceUpdateFailure, Unit>
}
