package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.ShareLock
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ShareLockStoreTest {
    @TempDir lateinit var directory: File

    private fun store() = FileShareLockStore(File(directory, "share-lock"), Dispatchers.Unconfined)
    private fun key(kind: MediaKind, id: Long) = MediaKey.create("external_primary", kind, id).getOrNull()!!

    @Test fun `a lock of each kind is still there after the app restarts`() = runBlocking {
        val locks = listOf(
            ShareLock.Items(listOf(key(MediaKind.IMAGE, 7), key(MediaKind.VIDEO, 9), key(MediaKind.IMAGE, Long.MAX_VALUE))),
            ShareLock.Album(AlbumId("external_primary", "Pictures/رحلة ٢٠٢٤/")),
            ShareLock.Folder(FolderId("0000-0000", "DCIM/")),
        )
        for (lock in locks) {
            assertTrue(store().lock(lock))
            val restarted = store()
            assertTrue(restarted.active.value)
            assertEquals(lock, restarted.current())
            assertEquals(lock, restarted.observe().first())
        }
    }

    @Test fun `unlocking removes the lock for the next start too`() = runBlocking {
        val store = store()
        assertFalse(store.active.value)
        assertNull(store.current())
        store.lock(ShareLock.Album(AlbumId("external_primary", "DCIM/Camera/")))
        assertTrue(store.active.value)
        assertTrue(store.unlock())
        assertFalse(store.active.value)
        assertNull(store.current())
        assertFalse(store().active.value)
        assertNull(store().current())
    }

    @Test fun `a lock saved while its caller is cancelled still reports locked`() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val store = FileShareLockStore(File(directory, "share-lock"), io)
        val caller = launch(UnconfinedTestDispatcher(testScheduler)) { store.lock(ShareLock.Album(AlbumId("external_primary", "DCIM/"))) }
        caller.cancel()
        advanceUntilIdle()
        assertTrue(File(directory, "share-lock").exists())
        assertTrue(store.active.value)
        assertEquals(ShareLock.Album(AlbumId("external_primary", "DCIM/")), store.current())
    }

    @Test fun `a damaged lock file stays locked and shows nothing`() = runBlocking {
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0, 0, 0, 9), byteArrayOf(0, 0, 0, 1, 1, 0, 0, 0, 5, 0, 3))) {
            File(directory, "share-lock").writeBytes(bytes)
            val store = store()
            assertTrue(store.active.value)
            assertEquals(ShareLock.Items(emptyList()), store.current())
        }
    }
}
