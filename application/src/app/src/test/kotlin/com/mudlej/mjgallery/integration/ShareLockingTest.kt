package com.mudlej.mjgallery.integration

import android.app.Activity
import com.mudlej.mjgallery.R
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.library.ShareLockStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShareLockingTest {
    private class Unlock(var secure: Boolean) : DeviceUnlock {
        override fun isDeviceSecure() = secure
        override fun prompt(activity: Activity) = UnlockPrompt { done -> done(UnlockResult.SUCCEEDED); {} }
    }

    private class Store(var writes: Boolean = true) : ShareLockStore {
        val lock = MutableStateFlow<ShareLock?>(null)
        override val active = MutableStateFlow(false)
        override suspend fun current() = lock.value
        override fun observe(): Flow<ShareLock?> = lock
        override suspend fun lock(lock: ShareLock): Boolean {
            if (writes) {
                this.lock.value = lock
                active.value = true
            }
            return writes
        }
        override suspend fun unlock(): Boolean {
            lock.value = null
            active.value = false
            return true
        }
    }

    private val album = ShareLock.Album(AlbumId("external_primary", "DCIM/Camera/"))

    @Test fun `a phone with no screen lock cannot lock for viewing, since anyone could unlock it`() = runBlocking {
        val store = Store()
        assertEquals(R.string.mj_lock_needs_screen_lock, ShareLocking(store, Unlock(false), HiddenAccess(Unlock(false))).lock(album))
        assertFalse(store.active.value)
    }

    @Test fun `locking closes Hidden and reports a lock that could not be saved`() = runBlocking {
        val unlock = Unlock(true)
        val hidden = HiddenAccess(unlock)
        hidden.requestOpen(1) { unlock.prompt(Activity()) }
        assertTrue(hidden.unlocked.value)
        val store = Store()
        assertNull(ShareLocking(store, unlock, hidden).lock(album))
        assertTrue(store.active.value)
        assertFalse(hidden.unlocked.value)
        assertEquals(R.string.mj_lock_failed, ShareLocking(Store(writes = false), unlock, hidden).lock(album))
    }
}
