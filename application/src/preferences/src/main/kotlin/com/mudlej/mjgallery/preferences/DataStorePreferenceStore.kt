package com.mudlej.mjgallery.preferences

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.isValidSecondaryRouteStack
import com.mudlej.mjgallery.domain.navigation.isValidForRoot
import com.mudlej.mjgallery.domain.navigation.HiddenRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SearchRouteDescriptor
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val PREFERENCE_STORE_FILE_NAME = "mj_gallery_preferences"

class PreferenceStores internal constructor(
    val preferences: PreferenceStore,
    val lastViewed: LastViewedMediaStore,
)

fun createPreferenceStores(
    context: Context,
    processScope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
    nextDiagnosticId: () -> DiagnosticId,
): PreferenceStores {
    val dataStore = createPreferenceDataStore(
        scope = processScope,
        produceFile = { context.preferencesDataStoreFile(PREFERENCE_STORE_FILE_NAME) },
    )
    return PreferenceStores(
        DataStorePreferenceStore(dataStore, ioDispatcher, nextDiagnosticId),
        DataStoreLastViewedMediaStore(dataStore, ioDispatcher, nextDiagnosticId),
    )
}

internal fun createPreferenceDataStore(
    scope: CoroutineScope,
    produceFile: () -> File,
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    migrations = PREFERENCE_MIGRATIONS,
    scope = scope,
    produceFile = produceFile,
)

internal val PREFERENCE_MIGRATIONS: List<DataMigration<Preferences>> = listOf(
    AppearancePreferenceMigration,
    SettingsNavigationMigration,
    MediaSurfacePreferenceMigration,
)

internal object AppearancePreferenceMigration : DataMigration<Preferences> {
    private val palette = stringPreferencesKey("palette")
    private val pinnedPaletteSeed = longPreferencesKey("pinned_palette_seed")
    private val effect = stringPreferencesKey("effect")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[palette] == "PINNED" ||
            currentData[pinnedPaletteSeed] != null ||
            currentData[effect] != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val migrated = currentData.toMutablePreferences()
        if (currentData[palette] == "PINNED") {
            migrated[palette] = when (currentData[pinnedPaletteSeed]) {
                0xff6750a4L -> AppPalette.VIOLET
                0xff006874L -> AppPalette.OCEAN
                0xff386a20L -> AppPalette.FOREST
                0xff984061L -> AppPalette.ROSE
                else -> AppPalette.VIOLET
            }.name
        }
        migrated.remove(pinnedPaletteSeed)
        migrated.remove(effect)
        return migrated.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal object SettingsNavigationMigration : DataMigration<Preferences> {
    private val secondaryRoutes = stringPreferencesKey("secondary_routes")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[secondaryRoutes]?.let(::migrateSettingsRoutes) != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val encoded = currentData[secondaryRoutes] ?: return currentData
        val migratedRoutes = migrateSettingsRoutes(encoded) ?: return currentData
        return currentData.toMutablePreferences().apply {
            this[secondaryRoutes] = migratedRoutes
        }.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal object MediaSurfacePreferenceMigration : DataMigration<Preferences> {
    private val secondaryRoutes = stringPreferencesKey("secondary_routes")
    private val albumContentDensity = stringPreferencesKey("album_content_grid_columns")
    private val compactAlbums = stringPreferencesKey("albums_grid_compact_columns")
    private val expandedAlbums = stringPreferencesKey("albums_grid_expanded_columns")
    private val compactAlbumContent = stringPreferencesKey("album_content_grid_compact_columns")
    private val expandedAlbumContent = stringPreferencesKey("album_content_grid_expanded_columns")
    private val obsoleteKeys = listOf(
        compactAlbums,
        expandedAlbums,
        compactAlbumContent,
        expandedAlbumContent,
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        obsoleteKeys.any { it in currentData } ||
            currentData[secondaryRoutes]?.let(::migrateMediaSurfaceSettingsTarget) != null

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            if (currentData[albumContentDensity] == null) {
                val compact = currentData[compactAlbumContent]
                val expanded = currentData[expandedAlbumContent]
                this[albumContentDensity] = when {
                    compact != null -> compact.takeIf {
                        decodeTimelineGridColumnChoice(it, TimelineGridProfile.COMPACT) != null
                    } ?: MediaGridDensity.AUTOMATIC.name
                    expanded != null -> expanded.takeIf {
                        decodeTimelineGridColumnChoice(it, TimelineGridProfile.EXPANDED) != null
                    } ?: MediaGridDensity.AUTOMATIC.name
                    else -> MediaGridDensity.AUTOMATIC.name
                }
            }
            obsoleteKeys.forEach(::remove)
            currentData[secondaryRoutes]
                ?.let(::migrateMediaSurfaceSettingsTarget)
                ?.let { this[secondaryRoutes] = it }
        }.toPreferences()

    override suspend fun cleanUp() = Unit
}

internal fun migrateMediaSurfaceSettingsTarget(encoded: String): String? {
    val routes = try {
        Json.parseToJsonElement(encoded) as? JsonArray
    } catch (_: SerializationException) {
        null
    } ?: return null
    var changed = false
    val migrated = routes.map { element ->
        val route = element as? JsonObject ?: return@map element
        if ((route["type"] as? JsonPrimitive)?.content != "appearance") return@map element
        val target = (route["target"] as? JsonPrimitive)?.content ?: return@map element
        when (target) {
            "COMPACT_ALBUMS_GRID", "EXPANDED_ALBUMS_GRID" -> {
                changed = true
                JsonObject(route.filterKeys { it != "target" })
            }
            "COMPACT_ALBUM_CONTENT_GRID", "EXPANDED_ALBUM_CONTENT_GRID" -> {
                changed = true
                JsonObject(route + ("target" to JsonPrimitive("ALBUM_CONTENT_GRID")))
            }
            else -> element
        }
    }
    return JsonArray(migrated).toString().takeIf { changed }
}

internal fun migrateSettingsRoutes(encoded: String): String? {
    val routes = try {
        Json.parseToJsonElement(encoded) as? JsonArray
    } catch (_: SerializationException) {
        null
    } ?: return null
    val settings = routes.firstOrNull() as? JsonObject ?: return null
    if ((settings["type"] as? JsonPrimitive)?.content != "settings") return null
    val hub = JsonObject(mapOf("type" to JsonPrimitive("settings")))
    val legacySection = settings["section"]
    val migrated = if (legacySection != null) {
        val recognized = legacySection is JsonNull ||
            (legacySection is JsonPrimitive && legacySection.content in LEGACY_SETTINGS_SECTIONS)
        if (!recognized) return null
        val tail = routes.drop(1)
        when {
            tail.isNotEmpty() -> listOf(hub) + tail
            legacySection is JsonNull -> listOf(hub)
            legacySection.content == "DIAGNOSTICS" -> listOf(
                hub,
                JsonObject(mapOf("type" to JsonPrimitive("diagnostics"))),
            )
            else -> listOf(
                hub,
                JsonObject(mapOf("type" to JsonPrimitive("appearance"))),
            )
        }
    } else {
        val categoryRoute = routes.getOrNull(1) as? JsonObject ?: return null
        if ((categoryRoute["type"] as? JsonPrimitive)?.content != "settings_category") {
            return null
        }
        val category = (categoryRoute["category"] as? JsonPrimitive)?.content ?: return null
        if (category !in LEGACY_SETTINGS_CATEGORIES) return null
        val target = categoryRoute["target"]
        if (target != null && target !is JsonNull && target !is JsonPrimitive) return null
        val appearance = JsonObject(
            buildMap {
                put("type", JsonPrimitive("appearance"))
                if (target != null) put("target", target)
            },
        )
        listOf(hub, appearance) + routes.drop(2)
    }
    val legacyCandidate = JsonArray(migrated).toString()
    val candidate = migrateMediaSurfaceSettingsTarget(legacyCandidate) ?: legacyCandidate
    val decoded = try {
        Json.decodeFromString<List<SecondaryRouteDescriptor>>(candidate)
    } catch (_: SerializationException) {
        return null
    }
    return candidate.takeIf { decoded.isValidSecondaryRouteStack() }
}

private val LEGACY_SETTINGS_SECTIONS = setOf("LANGUAGE", "APPEARANCE", "DIAGNOSTICS")
private val LEGACY_SETTINGS_CATEGORIES = setOf("LANGUAGE", "TIMELINE_GRID", "APPEARANCE")

internal class DataStorePreferenceStore(
    private val dataStore: DataStore<Preferences>,
    private val ioDispatcher: CoroutineDispatcher,
    private val nextDiagnosticId: () -> DiagnosticId,
) : PreferenceStore {
    override val state: Flow<PreferenceLoadState> = dataStore.data
        .map(::decodeLoadState)
        .distinctUntilChanged()
        .catch { failure ->
            when (failure) {
                is CancellationException -> throw failure
                is IOException, is SecurityException -> emit(readFailure(PreferenceFailureCode.STORAGE_UNAVAILABLE))
                else -> throw failure
            }
        }
        .onStart { emit(PreferenceLoadState.Loading) }
        .flowOn(ioDispatcher)

    override suspend fun updateNavigation(
        selectedRoot: RootDestination,
        secondaryRoutes: List<SecondaryRouteDescriptor>,
    ): Either<PreferenceUpdateFailure, Unit> {
        if (!secondaryRoutes.isValidForRoot(selectedRoot)) {
            return PreferenceUpdateFailure(
                code = PreferenceFailureCode.WRITE_REJECTED,
                diagnosticId = nextDiagnosticId(),
            ).left()
        }
        return update {
            it[Keys.selectedRoot] = selectedRoot.name
            it[Keys.secondaryRoutes] = Json.encodeToString(secondaryRoutes.withoutHiddenOrSearch())
        }
    }

    override suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit> =
        update { it[Keys.locale] = locale.name }

    override suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit> =
        update { it[Keys.theme] = theme.name }

    override suspend fun updatePalette(
        palette: AppPalette,
    ): Either<PreferenceUpdateFailure, Unit> = update {
        it[Keys.palette] = palette.name
    }

    override suspend fun updateTimelineGridColumns(
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice,
    ): Either<PreferenceUpdateFailure, Unit> {
        if (!choice.isValidFor(profile)) return writeFailure().left()
        return update {
            it[Keys.timelineGridColumns(profile)] = choice.name
        }
    }

    override suspend fun updateMediaGridDensity(
        surface: MediaGridSurface,
        profile: TimelineGridProfile,
        density: MediaGridDensity,
    ): Either<PreferenceUpdateFailure, Unit> = update {
        it[Keys.mediaGridDensity(surface, profile)] = density.name
    }

    override suspend fun updateAlbumsLayout(
        layout: CollectionLayout,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[Keys.albumsLayout] = layout.name }

    override suspend fun updateFoldersLayout(
        layout: CollectionLayout,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[Keys.foldersLayout] = layout.name }

    override suspend fun updateSort(
        surface: MediaSortSurface,
        field: MediaSortField,
        direction: TimelineDirection,
    ): Either<PreferenceUpdateFailure, Unit> {
        require(surface != MediaSortSurface.TIMELINE || field in TIMELINE_SORT_FIELDS)
        return update {
            it[Keys.sortDirection(surface)] = direction.name
            it[if (surface == MediaSortSurface.TIMELINE) Keys.timelineSortField else Keys.albumContentSortField] = field.name
        }
    }

    override suspend fun updateTrashSort(
        field: TrashSortField,
        direction: TimelineDirection,
    ): Either<PreferenceUpdateFailure, Unit> = update {
        it[Keys.trashSortField] = field.name
        it[Keys.trashSortDirection] = direction.name
    }

    override suspend fun updateNavigationAnimations(
        enabled: Boolean,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[Keys.navigationAnimations] = enabled }

    override suspend fun updateConfirmTrash(
        enabled: Boolean,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[Keys.confirmTrash] = enabled }

    override suspend fun updateShareChoice(
        choice: ShareChoice?,
    ): Either<PreferenceUpdateFailure, Unit> = update {
        if (choice == null) it.remove(Keys.shareChoice) else it[Keys.shareChoice] = choice.name
    }

    override suspend fun updateCleanSharedVideos(
        enabled: Boolean,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[Keys.cleanSharedVideos] = enabled }

    override suspend fun updateToggle(
        toggle: AppToggle,
        enabled: Boolean,
    ): Either<PreferenceUpdateFailure, Unit> = update { it[booleanPreferencesKey(toggle.key)] = enabled }

    override suspend fun updateChoice(choice: AppChoice, value: Enum<*>): Either<PreferenceUpdateFailure, Unit> {
        require(value in choice.options)
        return update { it[stringPreferencesKey(choice.key)] = value.name }
    }

    override suspend fun recordHideTipShown(): Either<PreferenceUpdateFailure, Unit> = update {
        it[Keys.hideTipShown] = (it[Keys.hideTipShown] ?: 0).coerceAtLeast(0).let { shown ->
            if (shown == Int.MAX_VALUE) shown else shown + 1
        }
    }

    override suspend fun disableHideTip(): Either<PreferenceUpdateFailure, Unit> =
        update { it[Keys.hideTipEnabled] = false }

    private suspend fun update(
        mutate: (MutablePreferences) -> Unit,
    ): Either<PreferenceUpdateFailure, Unit> = try {
        dataStore.edit(mutate)
        Unit.right()
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: IOException) {
        writeFailure().left()
    } catch (_: SecurityException) {
        writeFailure().left()
    }

    private fun decodeLoadState(stored: Preferences): PreferenceLoadState = PreferenceLoadState.Ready(decode(stored))

    private fun decode(stored: Preferences): AppPreferences {
        val root = stored.enumValue(Keys.selectedRoot, RootDestination.TIMELINE)
        val secondaryRoutes = stored.secondaryRoutes(root) ?: emptyList()
        val locale = stored.enumValue(Keys.locale, AppLocale.SYSTEM)
        val theme = stored.enumValue(Keys.theme, AppTheme.SYSTEM)
        val palette = stored.enumValue(Keys.palette, AppPalette.DYNAMIC)
        val compactTimelineGridColumns = decodeTimelineGridColumnChoice(
            storedValue = stored[Keys.compactTimelineGridColumns],
            profile = TimelineGridProfile.COMPACT,
        ) ?: TimelineGridColumnChoice.AUTOMATIC
        val expandedTimelineGridColumns = decodeTimelineGridColumnChoice(
            storedValue = stored[Keys.expandedTimelineGridColumns],
            profile = TimelineGridProfile.EXPANDED,
        ) ?: TimelineGridColumnChoice.AUTOMATIC
        val albumContentGridDensity = stored.enumValue(
            Keys.albumContentGridDensity,
            MediaGridDensity.AUTOMATIC,
        )
        val albumsGridDensity = stored.enumValue(Keys.albumsGridDensity, MediaGridDensity.AUTOMATIC)
        val expandedAlbumsGridDensity = stored.enumValue(Keys.expandedAlbumsGridDensity, MediaGridDensity.AUTOMATIC)
        val expandedAlbumContentGridDensity = stored.enumValue(Keys.expandedAlbumContentGridDensity, MediaGridDensity.AUTOMATIC)
        val folderMediaGridDensity = stored.enumValue(
            Keys.folderMediaGridDensity,
            MediaGridDensity.AUTOMATIC,
        )
        val expandedFolderMediaGridDensity = stored.enumValue(Keys.expandedFolderMediaGridDensity, MediaGridDensity.AUTOMATIC)
        val albumsLayout = stored.enumValue(Keys.albumsLayout, CollectionLayout.GRID)
        val foldersLayout = stored.enumValue(Keys.foldersLayout, CollectionLayout.LIST)
        return AppPreferences(
            selectedRoot = root,
            locale = locale,
            theme = theme,
            palette = palette,
            compactTimelineGridColumns = compactTimelineGridColumns,
            expandedTimelineGridColumns = expandedTimelineGridColumns,
            albumContentGridDensity = albumContentGridDensity,
            expandedAlbumContentGridDensity = expandedAlbumContentGridDensity,
            albumsGridDensity = albumsGridDensity,
            expandedAlbumsGridDensity = expandedAlbumsGridDensity,
            folderMediaGridDensity = folderMediaGridDensity,
            expandedFolderMediaGridDensity = expandedFolderMediaGridDensity,
            albumsLayout = albumsLayout,
            foldersLayout = foldersLayout,
            timelineSortDirection = stored.enumValue(Keys.timelineSortDirection, TimelineDirection.NEWEST_FIRST),
            albumContentSortDirection = stored.enumValue(Keys.albumContentSortDirection, TimelineDirection.NEWEST_FIRST),
            albumContentSortField = stored.enumValue(Keys.albumContentSortField, MediaSortField.DATE_TAKEN),
            timelineSortField = stored.enumValue(Keys.timelineSortField, MediaSortField.DATE_TAKEN)
                .takeIf { it in TIMELINE_SORT_FIELDS } ?: MediaSortField.DATE_TAKEN,
            trashSortField = stored.enumValue(Keys.trashSortField, TrashSortField.DATE_DELETED),
            trashSortDirection = stored.enumValue(Keys.trashSortDirection, TimelineDirection.NEWEST_FIRST),
            navigationAnimations = stored[Keys.navigationAnimations] ?: true,
            confirmTrash = stored[Keys.confirmTrash] ?: true,
            shareChoice = stored[Keys.shareChoice]?.let { value -> ShareChoice.entries.firstOrNull { it.name == value } },
            cleanSharedVideos = stored[Keys.cleanSharedVideos] ?: false,
            hideTipShown = (stored[Keys.hideTipShown] ?: 0).coerceAtLeast(0),
            hideTipEnabled = stored[Keys.hideTipEnabled] ?: true,
            secondaryRoutes = secondaryRoutes,
            toggles = AppToggle.entries.mapNotNull { toggle ->
                stored[booleanPreferencesKey(toggle.key)]?.let { toggle to it }
            }.toMap(),
            choices = AppChoice.entries.mapNotNull { choice ->
                stored[stringPreferencesKey(choice.key)]?.let { choice to choice.option(it).name }
            }.toMap(),
        )
    }

    private fun Preferences.secondaryRoutes(root: RootDestination): List<SecondaryRouteDescriptor>? {
        val encoded = this[Keys.secondaryRoutes] ?: return emptyList()
        return try {
            Json.decodeFromString<List<SecondaryRouteDescriptor>>(encoded)
                .takeIf { it.isValidForRoot(root) }
                ?.withoutHiddenOrSearch()
        } catch (_: SerializationException) {
            null
        }
    }

    private inline fun <reified T : Enum<T>> Preferences.enumValue(
        key: Preferences.Key<String>,
        default: T,
    ): T {
        val value = this[key] ?: return default
        return enumValues<T>().firstOrNull { it.name == value } ?: default
    }

    private fun readFailure(code: PreferenceFailureCode): PreferenceLoadState.Failed =
        PreferenceLoadState.Failed(PreferenceReadFailure(code, nextDiagnosticId()))

    private fun writeFailure(): PreferenceUpdateFailure = PreferenceUpdateFailure(
        code = PreferenceFailureCode.WRITE_REJECTED,
        diagnosticId = nextDiagnosticId(),
    )

    private object Keys {
        val selectedRoot = stringPreferencesKey("selected_root")
        val secondaryRoutes = stringPreferencesKey("secondary_routes")
        val locale = stringPreferencesKey("locale")
        val theme = stringPreferencesKey("theme")
        val palette = stringPreferencesKey("palette")
        val compactTimelineGridColumns = stringPreferencesKey("timeline_grid_compact_columns")
        val expandedTimelineGridColumns = stringPreferencesKey("timeline_grid_expanded_columns")
        val albumContentGridDensity = stringPreferencesKey("album_content_grid_columns")
        val expandedAlbumContentGridDensity = stringPreferencesKey("album_content_grid_wide_columns")
        val albumsGridDensity = stringPreferencesKey("albums_grid_columns")
        val expandedAlbumsGridDensity = stringPreferencesKey("albums_grid_wide_columns")
        val folderMediaGridDensity = stringPreferencesKey("folder_media_grid_columns")
        val expandedFolderMediaGridDensity = stringPreferencesKey("folder_media_grid_wide_columns")
        val albumsLayout = stringPreferencesKey("albums_layout")
        val foldersLayout = stringPreferencesKey("folders_layout")
        val timelineSortDirection = stringPreferencesKey("timeline_sort_direction")
        val albumContentSortDirection = stringPreferencesKey("album_content_sort_direction")
        val albumContentSortField = stringPreferencesKey("album_content_sort_field")
        val timelineSortField = stringPreferencesKey("timeline_sort_field")
        val trashSortField = stringPreferencesKey("trash_sort_field")
        val trashSortDirection = stringPreferencesKey("trash_sort_direction")
        val navigationAnimations = booleanPreferencesKey("navigation_animations")
        val confirmTrash = booleanPreferencesKey("confirm_trash")
        val shareChoice = stringPreferencesKey("share_choice")
        val cleanSharedVideos = booleanPreferencesKey("clean_shared_videos")
        val hideTipShown = intPreferencesKey("hide_tip_shown")
        val hideTipEnabled = booleanPreferencesKey("hide_tip_enabled")

        fun timelineGridColumns(
            profile: TimelineGridProfile,
        ): Preferences.Key<String> = when (profile) {
            TimelineGridProfile.COMPACT -> compactTimelineGridColumns
            TimelineGridProfile.EXPANDED -> expandedTimelineGridColumns
        }

        fun mediaGridDensity(surface: MediaGridSurface, profile: TimelineGridProfile): Preferences.Key<String> = when (surface) {
            MediaGridSurface.ALBUMS -> if (profile == TimelineGridProfile.COMPACT) albumsGridDensity else expandedAlbumsGridDensity
            MediaGridSurface.ALBUM_CONTENT -> if (profile == TimelineGridProfile.COMPACT) albumContentGridDensity else expandedAlbumContentGridDensity
            MediaGridSurface.FOLDER_MEDIA -> if (profile == TimelineGridProfile.COMPACT) folderMediaGridDensity else expandedFolderMediaGridDensity
        }

        fun sortDirection(surface: MediaSortSurface): Preferences.Key<String> = when (surface) {
            MediaSortSurface.TIMELINE -> timelineSortDirection
            MediaSortSurface.ALBUM_CONTENT -> albumContentSortDirection
        }
    }
}

internal fun decodeTimelineGridColumnChoice(
    storedValue: String?,
    profile: TimelineGridProfile,
): TimelineGridColumnChoice? {
    if (storedValue == null) return TimelineGridColumnChoice.AUTOMATIC
    return TimelineGridColumnChoice.entries
        .firstOrNull { it.name == storedValue }
        ?.takeIf { it.isValidFor(profile) }
}

private fun List<SecondaryRouteDescriptor>.withoutHiddenOrSearch(): List<SecondaryRouteDescriptor> =
    takeUnless { HiddenRouteDescriptor in it || SearchRouteDescriptor in it }.orEmpty()
