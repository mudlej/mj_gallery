package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.navigation.AppearanceRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.PreferenceFailureCode
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.buffer
import okio.sink
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DataStorePreferenceStoreTest {
    @TempDir
    lateinit var tempDirectory: Path

    private var storeJob = SupervisorJob()
    private var storeScope = CoroutineScope(storeJob + Dispatchers.IO)
    private val diagnosticIds = object : DiagnosticIdGenerator {
        override fun nextId(): DiagnosticId =
            requireNotNull(DiagnosticId.create("preference-test").getOrNull())
    }

    @AfterEach
    fun closeStore() = runBlocking {
        storeJob.cancelAndJoin()
    }

    @Test
    fun `production factory runs appearance then navigation migrations before decode`() = runBlocking {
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
    fun `malformed compact and expanded values fail adapter decode`() = runBlocking {
        listOf(
            "timeline_grid_compact_columns" to "SIX",
            "timeline_grid_expanded_columns" to "UNKNOWN",
        ).forEachIndexed { index, (key, value) ->
            val file = preferencesFile("malformed-$index")
            seed(file, mutablePreferencesOf(stringPreferencesKey(key) to value))
            val loaded = createStore(file).state.first { it !is PreferenceLoadState.Loading }

            assertTrue(loaded is PreferenceLoadState.Failed)
            loaded as PreferenceLoadState.Failed
            assertEquals(PreferenceFailureCode.MALFORMED_STORED_VALUE, loaded.failure.code)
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

    private fun createStore(file: File): DataStorePreferenceStore = DataStorePreferenceStore(
        dataStore = createPreferenceDataStore(storeScope) { file },
        ioDispatcher = Dispatchers.IO,
        diagnosticIdGenerator = diagnosticIds,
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

    private fun preferencesFile(name: String): File =
        tempDirectory.resolve("$name.preferences_pb").toFile()
}
