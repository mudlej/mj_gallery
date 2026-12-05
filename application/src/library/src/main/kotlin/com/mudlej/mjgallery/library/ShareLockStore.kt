package com.mudlej.mjgallery.library

import android.content.Context
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.ShareLock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface ShareLockStore {
    val active: StateFlow<Boolean>
    suspend fun current(): ShareLock?
    fun observe(): Flow<ShareLock?>
    suspend fun lock(lock: ShareLock): Boolean
    suspend fun unlock(): Boolean
}

@Singleton
class FileShareLockStore internal constructor(
    private val file: File,
    private val io: CoroutineDispatcher,
) : ShareLockStore {
    @Inject constructor(@ApplicationContext context: Context, @LibraryIo io: CoroutineDispatcher) :
        this(File(context.filesDir, "share-lock"), io)

    private val mutex = Mutex()
    private var loaded = false
    private val lockState = MutableStateFlow<ShareLock?>(null)
    private val activeState = MutableStateFlow(file.exists())
    override val active: StateFlow<Boolean> = activeState.asStateFlow()

    override suspend fun current(): ShareLock? = mutex.withLock {
        if (!loaded) {
            lockState.value = withContext(io) { read() }
            loaded = true
        }
        lockState.value
    }

    override fun observe(): Flow<ShareLock?> = flow {
        current()
        emitAll(lockState)
    }

    override suspend fun lock(lock: ShareLock): Boolean = withContext(NonCancellable) {
        mutex.withLock {
            val written = withContext(io) { write(lock) }
            if (written) {
                loaded = true
                lockState.value = lock
                activeState.value = true
            }
            written
        }
    }

    override suspend fun unlock(): Boolean = withContext(NonCancellable) {
        mutex.withLock {
            val removed = withContext(io) { !file.exists() || file.delete() }
            if (removed) {
                loaded = true
                lockState.value = null
                activeState.value = false
            }
            removed
        }
    }

    private fun read(): ShareLock? {
        if (!file.exists()) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != VERSION) return UNREADABLE
                when (input.readByte().toInt()) {
                    ITEMS -> ShareLock.Items(List(input.readInt().also { if (it !in 0..MAX_ITEMS) return UNREADABLE }) {
                        val volume = input.readUTF()
                        val kind = MediaKind.fromCanonicalDiscriminator(input.readByte()).getOrNull() ?: return UNREADABLE
                        MediaKey.create(volume, kind, input.readLong()).getOrNull() ?: return UNREADABLE
                    })
                    ALBUM -> ShareLock.Album(AlbumId(input.readUTF(), input.readUTF()))
                    FOLDER -> ShareLock.Folder(FolderId(input.readUTF(), input.readUTF()))
                    else -> UNREADABLE
                }
            }
        } catch (_: IOException) {
            UNREADABLE
        } catch (_: IllegalArgumentException) {
            UNREADABLE
        }
    }

    private fun write(lock: ShareLock): Boolean {
        val pending = File(file.parentFile, file.name + ".tmp")
        return try {
            FileOutputStream(pending).use { stream ->
                val output = DataOutputStream(stream.buffered())
                output.writeInt(VERSION)
                when (lock) {
                    is ShareLock.Items -> {
                        output.writeByte(ITEMS)
                        output.writeInt(lock.keys.size)
                        lock.keys.forEach {
                            output.writeUTF(it.volumeName)
                            output.writeByte(it.kind.canonicalDiscriminator.toInt())
                            output.writeLong(it.mediaStoreId)
                        }
                    }
                    is ShareLock.Album -> {
                        output.writeByte(ALBUM)
                        output.writeUTF(lock.album.volumeName)
                        output.writeUTF(lock.album.relativePath)
                    }
                    is ShareLock.Folder -> {
                        output.writeByte(FOLDER)
                        output.writeUTF(lock.folder.volumeName)
                        output.writeUTF(lock.folder.relativePath)
                    }
                }
                output.flush()
                stream.fd.sync()
            }
            pending.renameTo(file)
        } catch (_: IOException) {
            pending.delete()
            false
        }
    }

    private companion object {
        const val VERSION = 1
        const val ITEMS = 1
        const val ALBUM = 2
        const val FOLDER = 3
        const val MAX_ITEMS = 1_000_000
        val UNREADABLE = ShareLock.Items(emptyList())
    }
}
