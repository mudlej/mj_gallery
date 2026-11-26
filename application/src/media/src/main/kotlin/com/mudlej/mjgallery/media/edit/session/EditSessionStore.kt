package com.mudlej.mjgallery.media.edit.session

import android.content.Context
import com.mudlej.mjgallery.media.edit.ContentHash
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

interface EditSessionStore {
    fun start(): String

    fun resume(id: String)

    fun append(id: String, position: Int, encode: () -> ByteArray)

    suspend fun put(id: String, bytes: ByteArray): ContentHash?

    suspend fun content(id: String, hash: ContentHash): ByteArray?

    suspend fun <T : Any> read(id: String, decode: (ByteArray) -> T?): EditSessionRead<T>

    suspend fun missing(id: String, hashes: Collection<ContentHash>): Set<ContentHash>

    fun end(id: String, discard: Boolean)

    fun sweep()

    suspend fun idle()
}

sealed interface EditSessionRead<out T> {
    class Restored<T>(val entries: List<Pair<Int, T>>, val torn: Boolean) : EditSessionRead<T>
    data object Missing : EditSessionRead<Nothing>
    data object Corrupt : EditSessionRead<Nothing>
}

const val EDIT_SESSION_HISTORY_LIMIT = 100
const val EDIT_SESSION_MAX_AGE_MS = 24L * 60 * 60 * 1000
const val EDIT_SESSION_SIZE_CAP = 256L shl 20
const val EDIT_SESSION_DIRECTORY = "edit-session"

@Module
@InstallIn(SingletonComponent::class)
internal object EditSessionModule {
    @Provides
    @Singleton
    fun store(@ApplicationContext context: Context): EditSessionStore =
        FileEditSessionStore({ File(context.noBackupFilesDir, EDIT_SESSION_DIRECTORY) })
}
