package com.mudlej.mjgallery.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LastViewedMediaStoreTest {
    private val id = requireNotNull(DiagnosticId.create("last-viewed-test").getOrNull())
    private val original = key(1)
    private val replacement = key(2)

    @Test
    fun `failed read stays explicit and retry recovers the same observation`() = runBlocking {
        val data = MemoryStore(original).apply { failRead = true }
        val store = store(data)
        val states = Channel<LastViewedMediaState>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { store.state.collect { states.send(it) } }
        try {
            assertEquals(LastViewedMediaState.Loading, states.next())
            val failure = states.next() as LastViewedMediaState.Failed
            assertEquals(PreferenceFailureCode.STORAGE_UNAVAILABLE, failure.failure.code)
            data.failRead = false
            store.retryRead()
            assertEquals(LastViewedMediaState.Ready(original), states.next())
        } finally { observer.cancelAndJoin() }
    }

    @Test
    fun `failed write never publishes an uncommitted marker and can be retried`() = runBlocking {
        val data = MemoryStore(original)
        val store = store(data)
        val states = Channel<LastViewedMediaState>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { store.state.collect { states.send(it) } }
        try {
            assertEquals(LastViewedMediaState.Loading, states.next())
            assertEquals(LastViewedMediaState.Ready(original), states.next())
            data.failWrite = true
            assertTrue(store.record(replacement) is Either.Left)
            assertTrue(states.tryReceive().isFailure)
            assertEquals(original, decodeLastViewedMedia(data.stored.value[LAST_VIEWED_MEDIA_KEY]!!))
            data.failWrite = false
            assertTrue(store.record(replacement) is Either.Right)
            assertEquals(LastViewedMediaState.Ready(replacement), states.next())
        } finally { observer.cancelAndJoin() }
    }

    @Test
    fun `successful write does not resubscribe to the data flow`() = runBlocking {
        val data = MemoryStore(original)
        val store = store(data)
        val states = Channel<LastViewedMediaState>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { store.state.collect { states.send(it) } }
        try {
            assertEquals(LastViewedMediaState.Loading, states.next())
            assertEquals(LastViewedMediaState.Ready(original), states.next())
            assertTrue(store.record(replacement) is Either.Right)
            assertEquals(LastViewedMediaState.Ready(replacement), states.next())
            assertEquals(1, data.collections)
        } finally { observer.cancelAndJoin() }
    }

    @Test
    fun `successful write restarts an observation after a read failure`() = runBlocking {
        val data = MemoryStore(original).apply { failRead = true }
        val store = store(data)
        val states = Channel<LastViewedMediaState>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { store.state.collect { states.send(it) } }
        try {
            states.next()
            assertTrue(states.next() is LastViewedMediaState.Failed)
            data.failRead = false
            assertTrue(store.record(replacement) is Either.Right)
            assertEquals(LastViewedMediaState.Ready(replacement), states.next())
        } finally { observer.cancelAndJoin() }
    }

    @Test
    fun `marker writes do not reemit application preferences and preference writes do not reemit marker`() = runBlocking {
        val data = MemoryStore(original)
        val lastViewed = store(data)
        val preferences = DataStorePreferenceStore(data, Dispatchers.Unconfined) { id }
        val appStates = mutableListOf<PreferenceLoadState>()
        val markerStates = mutableListOf<LastViewedMediaState>()
        val appEvents = Channel<PreferenceLoadState>(Channel.UNLIMITED)
        val markerEvents = Channel<LastViewedMediaState>(Channel.UNLIMITED)
        val appObserver = launch { preferences.state.collect { appStates += it; appEvents.send(it) } }
        val markerObserver = launch { lastViewed.state.collect { markerStates += it; markerEvents.send(it) } }
        try {
            assertEquals(PreferenceLoadState.Loading, withTimeout(5_000) { appEvents.receive() })
            val initial = withTimeout(5_000) { appEvents.receive() }
            assertEquals(LastViewedMediaState.Loading, markerEvents.next())
            assertEquals(LastViewedMediaState.Ready(original), markerEvents.next())
            assertTrue(lastViewed.record(replacement) is Either.Right)
            assertEquals(LastViewedMediaState.Ready(replacement), markerEvents.next())
            assertTrue(preferences.updateTheme(AppTheme.DARK) is Either.Right)
            val changed = withTimeout(5_000) { appEvents.receive() } as PreferenceLoadState.Ready
            assertEquals(AppTheme.DARK, changed.preferences.theme)
            assertTrue(lastViewed.record(original) is Either.Right)
            assertEquals(LastViewedMediaState.Ready(original), markerEvents.next())
            assertEquals(listOf(PreferenceLoadState.Loading, initial, changed), appStates)
            assertEquals(listOf(LastViewedMediaState.Loading, LastViewedMediaState.Ready(original),
                LastViewedMediaState.Ready(replacement), LastViewedMediaState.Ready(original)), markerStates)
        } finally { appObserver.cancelAndJoin(); markerObserver.cancelAndJoin() }
    }

    @Test
    fun `malformed stored marker reads as absent and a valid write repairs it`() = runBlocking {
        val data = MemoryStore().apply {
            stored.value = mutablePreferencesOf(LAST_VIEWED_MEDIA_KEY to "not base64!")
        }
        val store = store(data)
        assertEquals(LastViewedMediaState.Ready(null), store.state.first { it != LastViewedMediaState.Loading })
        assertTrue(store.record(replacement) is Either.Right)
        assertEquals(LastViewedMediaState.Ready(replacement), store.state.first { it != LastViewedMediaState.Loading })
    }

    @Test
    fun `programmer failures and cancellation propagate`() = runBlocking {
        val data = MemoryStore(original)
        val store = store(data)
        data.failure = IllegalStateException("defect")
        try {
            store.record(replacement)
            throw AssertionError("Expected programmer failure")
        } catch (failure: IllegalStateException) {
            assertEquals("defect", failure.message)
        }
        data.failure = CancellationException("cancelled")
        try {
            store.record(replacement)
            throw AssertionError("Expected cancellation")
        } catch (failure: CancellationException) {
            assertEquals("cancelled", failure.message)
        }
        assertFalse(data.stored.value[LAST_VIEWED_MEDIA_KEY] == encodeLastViewedMedia(replacement))
    }

    private fun store(data: DataStore<Preferences>) = DataStoreLastViewedMediaStore(data, Dispatchers.Unconfined) { id }
    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
    private suspend fun Channel<LastViewedMediaState>.next() = withTimeout(5_000) { receive() }

    private class MemoryStore(initial: MediaKey? = null) : DataStore<Preferences> {
        val stored = MutableStateFlow<Preferences>(initial?.let {
            mutablePreferencesOf(LAST_VIEWED_MEDIA_KEY to encodeLastViewedMedia(it))
        } ?: emptyPreferences())
        var failRead = false
        var failWrite = false
        var failure: RuntimeException? = null
        var collections = 0
        override val data: Flow<Preferences> = flow {
            collections++
            if (failRead) throw IOException("read failure")
            emitAll(stored)
        }
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            failure?.let { throw it }
            if (failWrite) throw IOException("write failure")
            return transform(stored.value).also { stored.value = it }
        }
    }
}
