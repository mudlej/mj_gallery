package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaSortField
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

class SortFieldPreferenceTest {
    @TempDir
    lateinit var tempDirectory: Path

    private val storeJob = SupervisorJob()
    private val storeScope = CoroutineScope(storeJob + Dispatchers.IO)

    @AfterEach
    fun closeStore() = runBlocking { storeJob.cancelAndJoin() }

    @Test
    fun `unknown sort field names open in date taken`() = runBlocking {
        listOf("timeline_sort_field", "album_content_sort_field").forEach { key ->
            val file = file("unknown-$key")
            seed(file, mutablePreferencesOf(stringPreferencesKey(key) to "CAPTURE_ORDER_V9"))

            val loaded = store(file).state.first { it !is PreferenceLoadState.Loading }

            assertTrue(loaded is PreferenceLoadState.Ready, key)
            loaded as PreferenceLoadState.Ready
            assertEquals(MediaSortField.DATE_TAKEN, loaded.preferences.sortField(MediaSortSurface.TIMELINE), key)
            assertEquals(MediaSortField.DATE_TAKEN, loaded.preferences.sortField(MediaSortSurface.ALBUM_CONTENT), key)
        }
    }

    @Test
    fun `a stored timeline field the timeline does not offer reads as date taken`() = runBlocking {
        val file = file("timeline-name")
        seed(file, mutablePreferencesOf(
            stringPreferencesKey("timeline_sort_field") to MediaSortField.NAME.name,
            stringPreferencesKey("album_content_sort_field") to MediaSortField.NAME.name,
        ))

        val preferences = ready(store(file))

        assertEquals(MediaSortField.DATE_TAKEN, preferences.sortField(MediaSortSurface.TIMELINE))
        assertEquals(MediaSortField.NAME, preferences.sortField(MediaSortSurface.ALBUM_CONTENT))
    }

    private fun store(file: File) = DataStorePreferenceStore(
        dataStore = createPreferenceDataStore(storeScope) { file },
        ioDispatcher = Dispatchers.IO,
        nextDiagnosticId = { requireNotNull(DiagnosticId.create("preference-test").getOrNull()) },
    )

    private suspend fun ready(store: DataStorePreferenceStore) =
        (store.state.first { it !is PreferenceLoadState.Loading } as PreferenceLoadState.Ready).preferences

    private suspend fun seed(file: File, preferences: Preferences) {
        requireNotNull(file.parentFile).mkdirs()
        file.sink().buffer().use { PreferencesSerializer.writeTo(preferences, it) }
    }

    private fun file(name: String): File = tempDirectory.resolve("$name.preferences_pb").toFile()
}
