package com.mudlej.mjgallery.integration

import android.app.Activity
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.RootKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HiddenAccessTest {
    private class FakeUnlock(var secure: Boolean = true) : DeviceUnlock, UnlockPrompt {
        var shown = 0
        var cancelled = 0
        var pending: ((UnlockResult) -> Unit)? = null
        override fun isDeviceSecure() = secure
        override fun prompt(activity: Activity): UnlockPrompt = this
        override fun show(onResult: (UnlockResult) -> Unit): () -> Unit {
            shown++
            pending = onResult
            return { cancelled++ }
        }
        fun answer(result: UnlockResult) = checkNotNull(pending).also { pending = null }.invoke(result)
    }

    private val unlock = FakeUnlock()
    private val access = HiddenAccess(unlock).apply { hostStarted() }
    private val hidden = MediaCollection(MediaCollectionMembership.Hidden)

    private fun open() = access.requestOpen { unlock }

    @Test fun aSuccessfulUnlockOpensHidden() {
        open()
        assertEquals(1, unlock.shown)
        assertFalse(access.unlocked.value)
        assertFalse(access.openRequested.value)
        unlock.answer(UnlockResult.SUCCEEDED)
        assertTrue(access.unlocked.value)
        assertTrue(access.openRequested.value)
        access.openConsumed()
        assertFalse(access.openRequested.value)
        assertTrue(access.allows(hidden))
    }

    @Test fun cancelOrErrorLeavesHiddenClosed() {
        for (result in listOf(UnlockResult.CANCELLED, UnlockResult.FAILED)) {
            open()
            unlock.answer(result)
            assertFalse(access.unlocked.value)
            assertFalse(access.openRequested.value)
            assertFalse(access.allows(hidden))
        }
        open()
        assertEquals(3, unlock.shown)
    }

    @Test fun aSecondRequestWhilePromptingShowsNoSecondPrompt() {
        open()
        open()
        assertEquals(1, unlock.shown)
    }

    @Test fun aDeviceWithoutAScreenLockOpensWithoutAPrompt() {
        unlock.secure = false
        open()
        assertEquals(0, unlock.shown)
        assertTrue(access.unlocked.value)
        assertTrue(access.openRequested.value)
    }

    @Test fun leavingTheAppEndsTheUnlockAndCancelsAPendingPrompt() {
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        access.hostStopped(changingConfigurations = false)
        assertFalse(access.unlocked.value)
        assertFalse(access.openRequested.value)
        assertFalse(access.allows(hidden))
        access.hostStarted()
        open()
        val late = checkNotNull(unlock.pending)
        access.hostStopped(changingConfigurations = false)
        assertEquals(1, unlock.cancelled)
        late(UnlockResult.SUCCEEDED)
        assertFalse(access.unlocked.value)
    }

    @Test fun movingBetweenOwnActivitiesOrRotatingKeepsTheUnlock() {
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        access.hostStarted()
        access.hostStopped(changingConfigurations = false)
        assertTrue(access.unlocked.value)
        access.hostStopped(changingConfigurations = true)
        access.hostStarted()
        assertTrue(access.unlocked.value)
        assertTrue(access.allows(hidden))
    }

    @Test fun closingHiddenEndsTheUnlock() {
        unlock.secure = false
        open()
        access.close()
        assertFalse(access.unlocked.value)
        assertFalse(access.allows(hidden))
    }

    @Test fun aViewerOverHiddenIsRefusedWithoutAnUnlockAndOtherViewersAreNot() {
        assertFalse(access.allows(hidden))
        assertTrue(access.allows(MediaCollection(MediaCollectionMembership.Timeline)))
        assertTrue(access.allows(MediaCollection(MediaCollectionMembership.Trash())))
    }

    @Test fun aPromptThatFailsToShowLeavesHiddenClosedAndRetryable() {
        access.requestOpen { UnlockPrompt { throw IllegalStateException() } }
        assertFalse(access.unlocked.value)
        open()
        assertEquals(1, unlock.shown)
    }

    @Test fun aRestoredStackKeepsHiddenOnlyWhileUnlocked() {
        val stack = mutableListOf<NavKey>(RootKey(RootDestination.TRASH), HiddenKey)
        stack.dropLockedHidden(access)
        assertEquals(listOf(RootKey(RootDestination.TRASH)), stack)
        unlock.secure = false
        open()
        val rotated = mutableListOf<NavKey>(RootKey(RootDestination.TRASH), HiddenKey)
        rotated.dropLockedHidden(access)
        assertEquals(listOf(RootKey(RootDestination.TRASH), HiddenKey), rotated)
    }
}
