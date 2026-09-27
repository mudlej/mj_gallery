package com.mudlej.mjgallery.preferences

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.navigation.RootDestination
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LastViewedPersistenceTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `last viewed marker survives main store reopen without changing application preferences`() = runBlocking {
        val id = requireNotNull(DiagnosticId.create("last-viewed-persistence").getOrNull())
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 71).getOrNull())
        val file = directory.resolve("mj_gallery_preferences.preferences_pb").toFile()
        val owner = SupervisorJob()
        try {
            val data = createPreferenceDataStore(CoroutineScope(owner + Dispatchers.IO)) { file }
            val preferences = DataStorePreferenceStore(data, Dispatchers.IO) { id }
            assertTrue(preferences.updateTheme(AppTheme.DARK) is Either.Right)
            assertTrue(preferences.updateNavigation(RootDestination.FOLDERS, emptyList()) is Either.Right)
            val marker = DataStoreLastViewedMediaStore(data, Dispatchers.IO) { id }
            assertEquals(LastViewedMediaState.Ready(null), marker.state.first { it is LastViewedMediaState.Ready })
            assertTrue(marker.record(key) is Either.Right)
        } finally { owner.cancelAndJoin() }

        val restartedOwner = SupervisorJob()
        try {
            val data = createPreferenceDataStore(CoroutineScope(restartedOwner + Dispatchers.IO)) { file }
            val marker = DataStoreLastViewedMediaStore(data, Dispatchers.IO) { id }
            assertEquals(LastViewedMediaState.Ready(key), marker.state.first { it is LastViewedMediaState.Ready })
            val preferences = DataStorePreferenceStore(data, Dispatchers.IO) { id }
            val restored = preferences.state.first { it is PreferenceLoadState.Ready } as PreferenceLoadState.Ready
            assertEquals(AppTheme.DARK, restored.preferences.theme)
            assertEquals(RootDestination.FOLDERS, restored.preferences.selectedRoot)
        } finally { restartedOwner.cancelAndJoin() }
    }
}
