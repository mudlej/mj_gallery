package com.mudlej.mjgallery.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

sealed interface LastViewedMediaState {
    data object Loading : LastViewedMediaState
    data class Ready(val key: MediaKey?) : LastViewedMediaState
    data class Failed(val failure: PreferenceReadFailure) : LastViewedMediaState
}

interface LastViewedMediaStore {
    val state: Flow<LastViewedMediaState>
    fun retryRead()
    suspend fun record(key: MediaKey): Either<PreferenceUpdateFailure, Unit>
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class DataStoreLastViewedMediaStore(
    private val store: DataStore<Preferences>,
    private val ioDispatcher: CoroutineDispatcher,
    private val nextDiagnosticId: () -> DiagnosticId,
) : LastViewedMediaStore {
    private val readAttempt = MutableStateFlow(0L)
    private val readFailed = MutableStateFlow(false)

    override val state: Flow<LastViewedMediaState> = readAttempt.flatMapLatest {
        store.data.map<Preferences, LastViewedMediaState> { stored ->
            readFailed.value = false
            val encoded = stored[LAST_VIEWED_MEDIA_KEY]
            LastViewedMediaState.Ready(encoded?.let(::decodeLastViewedMedia))
        }.catch { failure ->
            when (failure) {
                is IOException, is SecurityException -> {
                    readFailed.value = true
                    emit(readFailure(PreferenceFailureCode.STORAGE_UNAVAILABLE))
                }
                else -> throw failure
            }
        }
    }.onStart { emit(LastViewedMediaState.Loading) }
        .distinctUntilChanged()
        .flowOn(ioDispatcher)

    override fun retryRead() {
        readFailed.value = false
        readAttempt.update { it + 1 }
    }

    override suspend fun record(key: MediaKey): Either<PreferenceUpdateFailure, Unit> = withContext(ioDispatcher) {
        try {
            store.edit { it[LAST_VIEWED_MEDIA_KEY] = encodeLastViewedMedia(key) }
            if (readFailed.value) retryRead()
            Unit.right()
        } catch (_: IOException) {
            writeFailure().left()
        } catch (_: SecurityException) {
            writeFailure().left()
        }
    }

    private fun readFailure(code: PreferenceFailureCode): LastViewedMediaState =
        LastViewedMediaState.Failed(PreferenceReadFailure(code, nextDiagnosticId()))

    private fun writeFailure() = PreferenceUpdateFailure(PreferenceFailureCode.WRITE_REJECTED, nextDiagnosticId())
}

internal val LAST_VIEWED_MEDIA_KEY = stringPreferencesKey("last_viewed_media_key")

internal fun encodeLastViewedMedia(key: MediaKey): String =
    Base64.getEncoder().encodeToString(MediaKeyCodec().encode(key))

internal fun decodeLastViewedMedia(encoded: String): MediaKey? {
    val bytes = try {
        Base64.getDecoder().decode(encoded)
    } catch (_: IllegalArgumentException) {
        return null
    }
    return MediaKeyCodec().decode(bytes).getOrNull()
}
