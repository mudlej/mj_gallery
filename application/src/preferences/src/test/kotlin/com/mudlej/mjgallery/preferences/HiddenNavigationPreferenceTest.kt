package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.HiddenRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SearchRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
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
import okio.source
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HiddenNavigationPreferenceTest {
    @TempDir
    lateinit var tempDirectory: Path

    private val storeJob = SupervisorJob()
    private val storeScope = CoroutineScope(storeJob + Dispatchers.IO)

    @AfterEach
    fun closeStore() = runBlocking { storeJob.cancelAndJoin() }

    @Test
    fun `saving a stack with Hidden stores no Hidden route`() = runBlocking {
        val file = file("save")
        val store = store(file)

        assertTrue(store.updateNavigation(RootDestination.TRASH, listOf(HiddenRouteDescriptor)) is Either.Right)

        val saved = ready(store)
        assertEquals(RootDestination.TRASH, saved.selectedRoot)
        assertEquals(emptyList<Any>(), saved.secondaryRoutes)
        assertEquals("[]", read(file)[stringPreferencesKey("secondary_routes")])
    }

    @Test
    fun `a stored Hidden route reads back as an empty stack`() = runBlocking {
        val file = file("read")
        seed(file, mutablePreferencesOf(
            stringPreferencesKey("selected_root") to RootDestination.TRASH.name,
            stringPreferencesKey("secondary_routes") to """[{"type":"hidden"}]""",
        ))

        val restored = ready(store(file))

        assertEquals(RootDestination.TRASH, restored.selectedRoot)
        assertEquals(emptyList<Any>(), restored.secondaryRoutes)
    }

    @Test
    fun `a stack with Search is never saved and a stored one reads back empty`() = runBlocking {
        val file = file("search")
        val store = store(file)

        assertTrue(store.updateNavigation(RootDestination.TIMELINE, listOf(SearchRouteDescriptor)) is Either.Right)
        assertEquals("[]", read(file)[stringPreferencesKey("secondary_routes")])
        assertEquals(RootDestination.TIMELINE, ready(store).selectedRoot)
        storeJob.cancelAndJoin()

        val seeded = file("seeded-search")
        seed(seeded, mutablePreferencesOf(
            stringPreferencesKey("selected_root") to RootDestination.ALBUMS.name,
            stringPreferencesKey("secondary_routes") to """[{"type":"search"}]""",
        ))
        val restored = ready(DataStorePreferenceStore(
            dataStore = createPreferenceDataStore(CoroutineScope(SupervisorJob() + Dispatchers.IO)) { seeded },
            ioDispatcher = Dispatchers.IO,
            nextDiagnosticId = { requireNotNull(DiagnosticId.create("preference-test").getOrNull()) },
        ))
        assertEquals(RootDestination.ALBUMS, restored.selectedRoot)
        assertEquals(emptyList<Any>(), restored.secondaryRoutes)
    }

    @Test
    fun `stacks without Hidden are still saved`() = runBlocking {
        val store = store(file("other"))

        assertTrue(store.updateNavigation(RootDestination.TRASH, listOf(SettingsRouteDescriptor)) is Either.Right)

        assertEquals(listOf(SettingsRouteDescriptor), ready(store).secondaryRoutes)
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

    private suspend fun read(file: File): Preferences = file.source().buffer().use { PreferencesSerializer.readFrom(it) }

    private fun file(name: String): File = tempDirectory.resolve("$name.preferences_pb").toFile()
}
