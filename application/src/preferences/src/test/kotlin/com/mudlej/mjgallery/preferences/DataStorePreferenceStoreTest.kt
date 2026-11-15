package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.AppearanceRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.AlbumRouteDescriptor
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.FolderRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import java.io.File
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okio.buffer
import okio.sink
import okio.source
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DataStorePreferenceStoreTest {
    @TempDir
    lateinit var tempDirectory: Path

    private var storeJob = SupervisorJob()
    private var storeScope = CoroutineScope(storeJob + Dispatchers.IO)
    private val nextDiagnosticId = {
        requireNotNull(DiagnosticId.create("preference-test").getOrNull())
    }

    @AfterEach
    fun closeStore() = runBlocking {
        storeJob.cancelAndJoin()
    }

    @Test
    fun `production factory runs appearance then navigation migrations before decode`() = runBlocking {
        assertEquals(
            listOf(
                AppearancePreferenceMigration,
                SettingsNavigationMigration,
                MediaSurfacePreferenceMigration,
            ),
            PREFERENCE_MIGRATIONS,
        )
        val file = preferencesFile("migrations")
        seed(
            file,
            mutablePreferencesOf(
                stringPreferencesKey("palette") to "PINNED",
                longPreferencesKey("pinned_palette_seed") to 0xff006874L,
                stringPreferencesKey("effect") to "LEGACY",
                stringPreferencesKey("secondary_routes") to
                    """[{"type":"settings"},{"type":"settings_category","category":"APPEARANCE","target":"EXPANDED_GRID"}]""",
            ),
        )

        val preferences = ready(createStore(file))

        assertEquals(AppPalette.OCEAN, preferences.palette)
        assertEquals(
            listOf(
                SettingsRouteDescriptor,
                AppearanceRouteDescriptor(AppearanceTarget.EXPANDED_GRID),
            ),
            preferences.secondaryRoutes,
        )
    }

    @Test
    fun `malformed active density and layout values fall back to their defaults`() = runBlocking {
        listOf(
            "timeline_grid_compact_columns" to "SIX",
            "timeline_grid_expanded_columns" to "UNKNOWN",
            "album_content_grid_columns" to "UNKNOWN",
            "album_content_grid_wide_columns" to "UNKNOWN",
            "albums_grid_wide_columns" to "UNKNOWN",
            "folder_media_grid_columns" to "UNKNOWN",
            "folder_media_grid_wide_columns" to "UNKNOWN",
            "albums_layout" to "UNKNOWN",
            "folders_layout" to "UNKNOWN",
            "timeline_sort_direction" to "UNKNOWN",
            "album_content_sort_direction" to "UNKNOWN",
        ).forEachIndexed { index, (key, value) ->
            val file = preferencesFile("malformed-$index")
            seed(file, mutablePreferencesOf(stringPreferencesKey(key) to value))
            val loaded = createStore(file).state.first { it !is PreferenceLoadState.Loading }

            assertTrue(loaded is PreferenceLoadState.Ready)
            restartScope()
        }
    }

    @Test
    fun `invalid compact six write is rejected without mutating stored choice`() = runBlocking {
        val store = createStore(preferencesFile("rejected-write"))
        assertTrue(
            store.updateTimelineGridColumns(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ) is Either.Right,
        )

        val rejected = store.updateTimelineGridColumns(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.SIX,
        )

        assertTrue(rejected is Either.Left)
        rejected as Either.Left
        assertEquals(PreferenceFailureCode.WRITE_REJECTED, rejected.value.code)
        assertEquals(TimelineGridColumnChoice.THREE, ready(store).compactTimelineGridColumns)
    }

    @Test
    fun `compact and expanded keys update independently`() = runBlocking {
        val store = createStore(preferencesFile("independent"))

        assertTrue(
            store.updateTimelineGridColumns(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.TWO,
            ) is Either.Right,
        )
        assertTrue(
            store.updateTimelineGridColumns(
                TimelineGridProfile.EXPANDED,
                TimelineGridColumnChoice.EIGHT,
            ) is Either.Right,
        )

        val preferences = ready(store)
        assertEquals(TimelineGridColumnChoice.TWO, preferences.compactTimelineGridColumns)
        assertEquals(TimelineGridColumnChoice.EIGHT, preferences.expandedTimelineGridColumns)
    }

    @Test
    fun `real file persists both grid profiles after DataStore reopen`() = runBlocking {
        val file = preferencesFile("reopen")
        val first = createStore(file)
        first.updateTimelineGridColumns(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.FOUR,
        )
        first.updateTimelineGridColumns(
            TimelineGridProfile.EXPANDED,
            TimelineGridColumnChoice.NINE,
        )
        assertEquals(TimelineGridColumnChoice.NINE, ready(first).expandedTimelineGridColumns)

        restartScope()
        val reopened = createStore(file)
        val preferences = ready(reopened)

        assertEquals(TimelineGridColumnChoice.FOUR, preferences.compactTimelineGridColumns)
        assertEquals(TimelineGridColumnChoice.NINE, preferences.expandedTimelineGridColumns)
    }

    @Test
    fun `collection grid choices survive fold unfold and reopen independently for every surface`() = runBlocking {
        val file = preferencesFile("collection-profiles")
        val store = createStore(file)
        for (surface in MediaGridSurface.entries) {
            assertTrue(store.updateMediaGridDensity(surface, TimelineGridProfile.COMPACT, MediaGridDensity.THREE) is Either.Right)
            assertTrue(store.updateMediaGridDensity(surface, TimelineGridProfile.EXPANDED, MediaGridDensity.SEVEN) is Either.Right)
        }
        for (profile in listOf(TimelineGridProfile.COMPACT, TimelineGridProfile.EXPANDED, TimelineGridProfile.COMPACT)) {
            val expected = if (profile == TimelineGridProfile.COMPACT) MediaGridDensity.THREE else MediaGridDensity.SEVEN
            for (surface in MediaGridSurface.entries) assertEquals(expected, ready(store).mediaGridDensity(surface, profile))
        }
        assertTrue(store.updateMediaGridDensity(
            MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.EXPANDED, MediaGridDensity.EIGHT,
        ) is Either.Right)
        restartScope()
        val reopened = ready(createStore(file))
        for (surface in MediaGridSurface.entries) {
            assertEquals(MediaGridDensity.THREE, reopened.mediaGridDensity(surface, TimelineGridProfile.COMPACT))
            assertEquals(
                if (surface == MediaGridSurface.ALBUM_CONTENT) MediaGridDensity.EIGHT else MediaGridDensity.SEVEN,
                reopened.mediaGridDensity(surface, TimelineGridProfile.EXPANDED),
            )
        }
    }

    @Test
    fun `media densities and collection layouts persist independently across reopen`() = runBlocking {
        val file = preferencesFile("surface-preferences-reopen")
        val first = createStore(file)
        assertTrue(first.updateMediaGridDensity(MediaGridSurface.ALBUMS, TimelineGridProfile.COMPACT, MediaGridDensity.THREE) is Either.Right)
        assertTrue(first.updateMediaGridDensity(
            MediaGridSurface.ALBUM_CONTENT,
            TimelineGridProfile.COMPACT,
            MediaGridDensity.FOUR,
        ) is Either.Right)
        assertTrue(first.updateMediaGridDensity(
            MediaGridSurface.FOLDER_MEDIA,
            TimelineGridProfile.COMPACT,
            MediaGridDensity.NINE,
        ) is Either.Right)
        assertTrue(first.updateAlbumsLayout(CollectionLayout.LIST) is Either.Right)
        assertTrue(first.updateFoldersLayout(CollectionLayout.GRID) is Either.Right)

        restartScope()
        val reopened = ready(createStore(file))

        assertEquals(MediaGridDensity.THREE, reopened.albumsGridDensity)
        assertEquals(MediaGridDensity.FOUR, reopened.albumContentGridDensity)
        assertEquals(MediaGridDensity.NINE, reopened.folderMediaGridDensity)
        assertEquals(CollectionLayout.LIST, reopened.albumsLayout)
        assertEquals(CollectionLayout.GRID, reopened.foldersLayout)
        assertEquals(TimelineGridColumnChoice.AUTOMATIC, reopened.compactTimelineGridColumns)
        assertEquals(TimelineGridColumnChoice.AUTOMATIC, reopened.expandedTimelineGridColumns)
    }

    @Test
    fun `sort directions default to newest first and persist independently across reopen`() = runBlocking {
        val file = preferencesFile("sort-direction-reopen")
        val first = createStore(file)
        assertEquals(TimelineDirection.NEWEST_FIRST, ready(first).timelineSortDirection)
        assertEquals(TimelineDirection.NEWEST_FIRST, ready(first).albumContentSortDirection)
        assertTrue(first.updateSort(MediaSortSurface.ALBUM_CONTENT, MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST) is Either.Right)

        restartScope()
        val second = createStore(file)
        assertEquals(TimelineDirection.NEWEST_FIRST, ready(second).sortDirection(MediaSortSurface.TIMELINE))
        assertEquals(TimelineDirection.OLDEST_FIRST, ready(second).sortDirection(MediaSortSurface.ALBUM_CONTENT))
        assertTrue(second.updateSort(MediaSortSurface.TIMELINE, MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST) is Either.Right)
        assertTrue(second.updateSort(MediaSortSurface.ALBUM_CONTENT, MediaSortField.DATE_TAKEN, TimelineDirection.NEWEST_FIRST) is Either.Right)

        restartScope()
        val reopened = ready(createStore(file))
        assertEquals(TimelineDirection.OLDEST_FIRST, reopened.timelineSortDirection)
        assertEquals(TimelineDirection.NEWEST_FIRST, reopened.albumContentSortDirection)
        assertEquals("OLDEST_FIRST", read(file)[stringPreferencesKey("timeline_sort_direction")])
        assertEquals("NEWEST_FIRST", read(file)[stringPreferencesKey("album_content_sort_direction")])
    }

    @Test
    fun `album content sort field defaults to date taken, persists with its direction and ignores unknown names`() = runBlocking {
        val file = preferencesFile("sort-field-reopen")
        val first = createStore(file)
        assertEquals(MediaSortField.DATE_TAKEN, ready(first).sortField(MediaSortSurface.ALBUM_CONTENT))
        assertTrue(first.updateSort(MediaSortSurface.ALBUM_CONTENT, MediaSortField.NAME, TimelineDirection.OLDEST_FIRST) is Either.Right)
        restartScope()
        val second = createStore(file)
        assertEquals(MediaSortField.NAME, ready(second).sortField(MediaSortSurface.ALBUM_CONTENT))
        assertEquals(TimelineDirection.OLDEST_FIRST, ready(second).sortDirection(MediaSortSurface.ALBUM_CONTENT))
        assertEquals(MediaSortField.DATE_TAKEN, ready(second).sortField(MediaSortSurface.TIMELINE))
        assertEquals("NAME", read(file)[stringPreferencesKey("album_content_sort_field")])
        assertTrue(second.updateSort(MediaSortSurface.TIMELINE, MediaSortField.DATE_ADDED, TimelineDirection.OLDEST_FIRST) is Either.Right)
        assertEquals("DATE_ADDED", read(file)[stringPreferencesKey("timeline_sort_field")])
        assertThrows(IllegalArgumentException::class.java) { runBlocking { second.updateSort(MediaSortSurface.TIMELINE, MediaSortField.NAME, TimelineDirection.NEWEST_FIRST) } }
    }

    @Test
    fun `album content migration prefers explicit compact then expanded and removes obsolete profile keys`() = runBlocking {
        val combinations = listOf(
            Triple("FOUR", "NINE", MediaGridDensity.FOUR),
            Triple(null, "NINE", MediaGridDensity.NINE),
            Triple(null, null, MediaGridDensity.AUTOMATIC),
        )
        combinations.forEachIndexed { index, (compact, expanded, expected) ->
            val file = preferencesFile("album-density-migration-$index")
            val source = mutablePreferencesOf(
                stringPreferencesKey("albums_grid_compact_columns") to "THREE",
                stringPreferencesKey("albums_grid_expanded_columns") to "SEVEN",
            ).apply {
                compact?.let { this[stringPreferencesKey("album_content_grid_compact_columns")] = it }
                expanded?.let { this[stringPreferencesKey("album_content_grid_expanded_columns")] = it }
            }
            seed(file, source)

            val preferences = ready(createStore(file))

            assertEquals(expected, preferences.albumContentGridDensity)
            val names = read(file).asMap().keys.mapTo(mutableSetOf()) { it.name }
            assertTrue("album_content_grid_columns" in names)
            assertTrue("albums_grid_compact_columns" !in names)
            assertTrue("albums_grid_expanded_columns" !in names)
            assertTrue("album_content_grid_compact_columns" !in names)
            assertTrue("album_content_grid_expanded_columns" !in names)
            restartScope()
        }
    }

    @Test
    fun `corrupt preferred legacy album density migrates to automatic`() = runBlocking {
        val cases = listOf(
            "UNKNOWN" to "NINE",
            "SIX" to null,
            null to "UNKNOWN",
        )
        cases.forEachIndexed { index, (compact, expanded) ->
            val file = preferencesFile("corrupt-album-density-$index")
            val source = mutablePreferencesOf().apply {
                compact?.let { this[stringPreferencesKey("album_content_grid_compact_columns")] = it }
                expanded?.let { this[stringPreferencesKey("album_content_grid_expanded_columns")] = it }
            }
            seed(file, source)

            val loaded = createStore(file).state.first { it !is PreferenceLoadState.Loading }

            assertTrue(loaded is PreferenceLoadState.Ready)
            assertEquals(MediaGridDensity.AUTOMATIC, (loaded as PreferenceLoadState.Ready).preferences.albumContentGridDensity)
            restartScope()
        }
    }

    @Test
    fun `obsolete album settings targets migrate to the nearest valid appearance destination`() = runBlocking {
        val cases = listOf(
            "COMPACT_ALBUMS_GRID" to AppearanceRouteDescriptor(),
            "EXPANDED_ALBUMS_GRID" to AppearanceRouteDescriptor(),
            "COMPACT_ALBUM_CONTENT_GRID" to AppearanceRouteDescriptor(AppearanceTarget.ALBUM_CONTENT_GRID),
            "EXPANDED_ALBUM_CONTENT_GRID" to AppearanceRouteDescriptor(AppearanceTarget.ALBUM_CONTENT_GRID),
        )
        cases.forEachIndexed { index, (legacyTarget, expected) ->
            val file = preferencesFile("obsolete-appearance-target-$index")
            seed(
                file,
                mutablePreferencesOf(
                    stringPreferencesKey("secondary_routes") to
                        """[{"type":"settings"},{"type":"appearance","target":"$legacyTarget"}]""",
                ),
            )

            val preferences = ready(createStore(file))

            assertEquals(listOf(SettingsRouteDescriptor, expected), preferences.secondaryRoutes)
            assertTrue(legacyTarget !in requireNotNull(read(file)[stringPreferencesKey("secondary_routes")]))
            restartScope()
        }
    }

    @Test
    fun `obsolete album targets migrate while upgrading the older settings category route`() = runBlocking {
        val cases = listOf(
            "COMPACT_ALBUMS_GRID" to AppearanceRouteDescriptor(),
            "EXPANDED_ALBUM_CONTENT_GRID" to AppearanceRouteDescriptor(AppearanceTarget.ALBUM_CONTENT_GRID),
        )
        cases.forEachIndexed { index, (legacyTarget, expected) ->
            val file = preferencesFile("obsolete-settings-category-target-$index")
            seed(file, mutablePreferencesOf(
                stringPreferencesKey("secondary_routes") to
                    """[{"type":"settings"},{"type":"settings_category","category":"APPEARANCE","target":"$legacyTarget"}]""",
            ))

            val preferences = ready(createStore(file))

            assertEquals(listOf(SettingsRouteDescriptor, expected), preferences.secondaryRoutes)
            restartScope()
        }
    }

    @Test
    fun `exact album route persists only beneath Albums`() = runBlocking {
        val file = preferencesFile("album-route")
        val store = createStore(file)
        val route = AlbumRouteDescriptor(AlbumId("card", "Pictures/Trips/"))

        assertTrue(store.updateNavigation(RootDestination.ALBUMS, listOf(route)) is Either.Right)
        assertEquals(listOf(route), ready(store).secondaryRoutes)
        assertTrue(store.updateNavigation(RootDestination.TIMELINE, listOf(route)) is Either.Left)

        restartScope()
        val reopened = ready(createStore(file))
        assertEquals(RootDestination.ALBUMS, reopened.selectedRoot)
        assertEquals(listOf(route), reopened.secondaryRoutes)
    }

    @Test
    fun `exact non-root folder route persists only beneath Folders`() = runBlocking {
        val file = preferencesFile("folder-route")
        val store = createStore(file)
        val routes = listOf(
            FolderRouteDescriptor(FolderId("card", "Pictures/")),
            FolderRouteDescriptor(FolderId("card", "Pictures/Trips/")),
        )

        assertTrue(store.updateNavigation(RootDestination.FOLDERS, routes) is Either.Right)
        restartScope()
        val reopened = ready(createStore(file))
        assertEquals(RootDestination.FOLDERS, reopened.selectedRoot)
        assertEquals(routes, reopened.secondaryRoutes)
    }

    @Test
    fun `corrupt directory route identities and unknown types open the root`() = runBlocking {
        val corrupt = listOf(
            RootDestination.ALBUMS to
                """[{"type":"album","album":{"volumeName":" ","relativePath":"Pictures/Test/"}}]""",
            RootDestination.FOLDERS to
                """[{"type":"folder","folder":{"volumeName":" ","relativePath":"Pictures/Test/"}}]""",
            RootDestination.FOLDERS to
                """[{"type":"folder","folder":{"volumeName":"external_primary","relativePath":""}}]""",
            RootDestination.FOLDERS to """[{"type":"folder_v99","folder":{}}]""",
        )
        corrupt.forEachIndexed { index, (root, routes) ->
            val file = preferencesFile("corrupt-route-$index")
            seed(file, mutablePreferencesOf(
                stringPreferencesKey("selected_root") to root.name,
                stringPreferencesKey("secondary_routes") to routes,
            ))
            val store = createStore(file)
            val loaded = store.state.first { it !is PreferenceLoadState.Loading }
            assertTrue(loaded is PreferenceLoadState.Ready)
            loaded as PreferenceLoadState.Ready
            assertEquals(root, loaded.preferences.selectedRoot)
            assertTrue(loaded.preferences.secondaryRoutes.isEmpty())
            restartScope()
        }
    }

    @Test
    fun `old complete preference file opens with exact keys tokens and route json`() = runBlocking {
        val file = preferencesFile("old-complete")
        val routes = """[{"type":"settings"},{"type":"diagnostics"}]"""
        seed(
            file,
            mutablePreferencesOf(
                stringPreferencesKey("selected_root") to "FOLDERS",
                stringPreferencesKey("secondary_routes") to routes,
                stringPreferencesKey("locale") to "ARABIC",
                stringPreferencesKey("theme") to "DARK",
                stringPreferencesKey("palette") to "AMBER",
                stringPreferencesKey("timeline_grid_compact_columns") to "FOUR",
                stringPreferencesKey("timeline_grid_expanded_columns") to "NINE",
            ),
        )

        val opened = ready(createStore(file))
        assertEquals(
            AppPreferences(
                selectedRoot = RootDestination.FOLDERS,
                locale = AppLocale.ARABIC,
                theme = AppTheme.DARK,
                palette = AppPalette.AMBER,
                compactTimelineGridColumns = TimelineGridColumnChoice.FOUR,
                expandedTimelineGridColumns = TimelineGridColumnChoice.NINE,
                secondaryRoutes = listOf(SettingsRouteDescriptor, DiagnosticsRouteDescriptor),
            ),
            opened,
        )

        restartScope()
        assertEquals(opened, ready(createStore(file)))
        assertEquals(
            setOf(
                "selected_root",
                "secondary_routes",
                "locale",
                "theme",
                "palette",
                "timeline_grid_compact_columns",
                "timeline_grid_expanded_columns",
            ),
            read(file).asMap().keys.mapTo(mutableSetOf()) { it.name },
        )
        assertEquals(routes, read(file)[stringPreferencesKey("secondary_routes")])
    }

    @Test
    fun `malformed stored value does not block other writes and can be repaired`() = runBlocking {
        val file = preferencesFile("malformed-write")
        seed(file, mutablePreferencesOf(stringPreferencesKey("theme") to "UNKNOWN"))
        val store = createStore(file)

        assertTrue(store.updatePalette(AppPalette.ROSE) is Either.Right)
        assertEquals("ROSE", read(file)[stringPreferencesKey("palette")])
        assertTrue(store.updateTheme(AppTheme.DARK) is Either.Right)
        assertEquals("DARK", read(file)[stringPreferencesKey("theme")])
    }

    @Test
    fun `storage io failures remain typed for reads and writes`() = runBlocking {
        val store = DataStorePreferenceStore(
            dataStore = FailingDataStore(IOException("unavailable")),
            ioDispatcher = Dispatchers.IO,
            nextDiagnosticId = nextDiagnosticId,
        )

        val loaded = store.state.first { it !is PreferenceLoadState.Loading }
        assertTrue(loaded is PreferenceLoadState.Failed)
        loaded as PreferenceLoadState.Failed
        assertEquals(PreferenceFailureCode.STORAGE_UNAVAILABLE, loaded.failure.code)

        val update = store.updateTheme(AppTheme.DARK)
        assertTrue(update is Either.Left)
        update as Either.Left
        assertEquals(PreferenceFailureCode.WRITE_REJECTED, update.value.code)
        assertTrue(
            store.updateMediaGridDensity(
                MediaGridSurface.ALBUM_CONTENT,
                TimelineGridProfile.EXPANDED,
                MediaGridDensity.EIGHT,
            ) is Either.Left,
        )
    }

    @Test
    fun `cancellation propagates from reads and writes`() {
        val store = DataStorePreferenceStore(
            dataStore = FailingDataStore(CancellationException("cancelled")),
            ioDispatcher = Dispatchers.IO,
            nextDiagnosticId = nextDiagnosticId,
        )

        assertThrows(CancellationException::class.java) {
            runBlocking { store.state.first { it !is PreferenceLoadState.Loading } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { store.updateTheme(AppTheme.DARK) }
        }
    }

    @Test
    fun `concurrent independent writes are serialized without losing either value`() = runBlocking {
        val store = createStore(preferencesFile("concurrent"))

        listOf(
            async { store.updateTheme(AppTheme.LIGHT) },
            async { store.updatePalette(AppPalette.TEAL) },
            async {
                store.updateTimelineGridColumns(
                    TimelineGridProfile.COMPACT,
                    TimelineGridColumnChoice.FIVE,
                )
            },
        ).awaitAll().forEach { assertTrue(it is Either.Right) }

        val preferences = ready(store)
        assertEquals(AppTheme.LIGHT, preferences.theme)
        assertEquals(AppPalette.TEAL, preferences.palette)
        assertEquals(TimelineGridColumnChoice.FIVE, preferences.compactTimelineGridColumns)
    }

    private fun createStore(file: File): DataStorePreferenceStore = DataStorePreferenceStore(
        dataStore = createPreferenceDataStore(storeScope) { file },
        ioDispatcher = Dispatchers.IO,
        nextDiagnosticId = nextDiagnosticId,
    )

    private suspend fun ready(store: DataStorePreferenceStore) =
        (store.state.first { it !is PreferenceLoadState.Loading } as PreferenceLoadState.Ready)
            .preferences

    private suspend fun restartScope() {
        storeJob.cancelAndJoin()
        storeJob = SupervisorJob()
        storeScope = CoroutineScope(storeJob + Dispatchers.IO)
    }

    private suspend fun seed(file: File, preferences: Preferences) {
        requireNotNull(file.parentFile).mkdirs()
        file.sink().buffer().use { sink ->
            PreferencesSerializer.writeTo(preferences, sink)
        }
    }

    private suspend fun read(file: File): Preferences = file.source().buffer().use { source ->
        PreferencesSerializer.readFrom(source)
    }

    private fun preferencesFile(name: String): File =
        tempDirectory.resolve("$name.preferences_pb").toFile()

    private class FailingDataStore(
        private val failure: Throwable,
    ) : androidx.datastore.core.DataStore<Preferences> {
        override val data = flow<Preferences> { throw failure }

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = throw failure
    }
}
