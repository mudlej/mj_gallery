package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConfirmationAndHideTipPreferenceTest {
    @TempDir
    lateinit var tempDirectory: Path

    private val storeJob = SupervisorJob()
    private val storeScope = CoroutineScope(storeJob + Dispatchers.IO)

    @AfterEach
    fun closeStore() = runBlocking { storeJob.cancelAndJoin() }

    @Test
    fun `a fresh store asks before trashing and shows the hide tip`() = runBlocking {
        val preferences = ready(store(file("fresh")))

        assertTrue(preferences.confirmTrash)
        assertEquals(0, preferences.hideTipShown)
        assertTrue(preferences.hideTipEnabled)
    }

    @Test
    fun `confirm trash is saved and read back`() = runBlocking {
        val file = file("confirm")
        val store = store(file)

        assertTrue(store.updateConfirmTrash(false).isRight())
        assertFalse(ready(store).confirmTrash)
        assertTrue(store.updateConfirmTrash(true).isRight())
        assertTrue(ready(store).confirmTrash)
    }

    @Test
    fun `a share choice is saved, read back, and cleared`() = runBlocking {
        val store = store(file("share"))

        assertEquals(null, ready(store).shareChoice)
        assertTrue(store.updateShareChoice(ShareChoice.WITHOUT_METADATA).isRight())
        assertEquals(ShareChoice.WITHOUT_METADATA, ready(store).shareChoice)
        assertTrue(store.updateShareChoice(null).isRight())
        assertEquals(null, ready(store).shareChoice)
    }

    @Test
    fun `cleaning shared videos is off by default and is saved and read back`() = runBlocking {
        val store = store(file("videos"))

        assertFalse(ready(store).cleanSharedVideos)
        assertTrue(store.updateCleanSharedVideos(true).isRight())
        assertTrue(ready(store).cleanSharedVideos)
        assertTrue(store.updateShareChoice(ShareChoice.ORIGINAL).isRight())
        assertTrue(ready(store).cleanSharedVideos)
        assertTrue(store.updateCleanSharedVideos(false).isRight())
        assertFalse(ready(store).cleanSharedVideos)
        assertEquals(ShareChoice.ORIGINAL, ready(store).shareChoice)
    }

    @Test
    fun `each recorded showing increments the count`() = runBlocking {
        val store = store(file("count"))

        repeat(3) { assertTrue(store.recordHideTipShown().isRight()) }

        assertEquals(3, ready(store).hideTipShown)
    }

    @Test
    fun `disabling the tip keeps the count`() = runBlocking {
        val store = store(file("disable"))
        store.recordHideTipShown()

        assertTrue(store.disableHideTip().isRight())

        val preferences = ready(store)
        assertFalse(preferences.hideTipEnabled)
        assertEquals(1, preferences.hideTipShown)
    }

    @Test
    fun `a negative stored count reads as zero and counts up from there`() = runBlocking {
        val file = file("negative")
        seed(file, mutablePreferencesOf(intPreferencesKey("hide_tip_shown") to -4))
        val store = store(file)

        assertEquals(0, ready(store).hideTipShown)
        store.recordHideTipShown()
        assertEquals(1, ready(store).hideTipShown)
    }

    private fun store(file: File) = DataStorePreferenceStore(
        dataStore = createPreferenceDataStore(storeScope) { file },
        ioDispatcher = Dispatchers.IO,
        nextDiagnosticId = { requireNotNull(DiagnosticId.create("preference-test").getOrNull()) },
    )

    private suspend fun ready(store: DataStorePreferenceStore) =
        (store.state.first { it is PreferenceLoadState.Ready } as PreferenceLoadState.Ready).preferences

    private suspend fun seed(file: File, preferences: Preferences) {
        requireNotNull(file.parentFile).mkdirs()
        file.sink().buffer().use { PreferencesSerializer.writeTo(preferences, it) }
    }

    private fun file(name: String): File = tempDirectory.resolve("$name.preferences_pb").toFile()
}
