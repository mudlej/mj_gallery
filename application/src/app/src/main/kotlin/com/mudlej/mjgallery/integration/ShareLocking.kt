package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.R
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.library.ShareLockStore
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShareLocking @Inject constructor(
    private val store: ShareLockStore,
    private val unlock: DeviceUnlock,
    private val hidden: HiddenAccess,
) {
    suspend fun lock(lock: ShareLock): Int? {
        if (!unlock.isDeviceSecure()) return R.string.mj_lock_needs_screen_lock
        hidden.close()
        return if (store.lock(lock)) null else R.string.mj_lock_failed
    }
}
