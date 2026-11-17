package com.mudlej.mjgallery.integration

import android.app.Activity
import com.mudlej.mjgallery.domain.media.AlbumId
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

    private companion object {
        const val TASK = 7
        const val OTHER_TASK = 9
    }

    private val unlock = FakeUnlock()
    private val access = HiddenAccess(unlock).apply { hostStarted(TASK) }
    private val hidden = MediaCollection(MediaCollectionMembership.Hidden())

    private fun open(task: Int = TASK) = access.requestOpen(task) { unlock }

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

    @Test fun aHiddenAlbumNeedsTheSameUnlock() {
        val album = MediaCollection(MediaCollectionMembership.Hidden(AlbumId("external_primary", "Pictures/Private/")))
        assertFalse(access.allows(album))
        open()
        unlock.answer(UnlockResult.CANCELLED)
        assertFalse(access.allows(album))
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        assertTrue(access.allows(album))
        assertTrue(access.allows(MediaCollection(MediaCollectionMembership.Album(AlbumId("external_primary", "Pictures/Private/")))))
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
        access.hostStopped(TASK, changingConfigurations = false)
        assertFalse(access.unlocked.value)
        assertFalse(access.openRequested.value)
        assertFalse(access.allows(hidden))
        access.hostStarted(TASK)
        open()
        val late = checkNotNull(unlock.pending)
        access.hostStopped(TASK, changingConfigurations = false)
        assertEquals(1, unlock.cancelled)
        late(UnlockResult.SUCCEEDED)
        assertFalse(access.unlocked.value)
    }

    @Test fun movingBetweenOwnActivitiesOrRotatingKeepsTheUnlock() {
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        access.hostStarted(TASK)
        access.hostStopped(TASK, changingConfigurations = false)
        assertTrue(access.unlocked.value)
        access.hostStopped(TASK, changingConfigurations = true)
        access.hostStarted(TASK)
        assertTrue(access.unlocked.value)
        assertTrue(access.allows(hidden))
    }

    @Test fun aSecondTaskDoesNotKeepTheUnlockAliveAfterItsOwnTaskLeaves() {
        access.hostStarted(OTHER_TASK)
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        access.hostStopped(TASK, changingConfigurations = false)
        assertFalse(access.unlocked.value)
        assertFalse(access.allows(hidden))
    }

    @Test fun anotherTaskLeavingKeepsTheUnlock() {
        access.hostStarted(OTHER_TASK)
        open()
        unlock.answer(UnlockResult.SUCCEEDED)
        access.hostStopped(OTHER_TASK, changingConfigurations = false)
        assertTrue(access.unlocked.value)
        access.hostStopped(TASK, changingConfigurations = false)
        assertFalse(access.unlocked.value)
    }

    @Test fun aPromptFromATaskThatLeavesIsCancelled() {
        access.hostStarted(OTHER_TASK)
        open()
        val late = checkNotNull(unlock.pending)
        access.hostStopped(TASK, changingConfigurations = false)
        assertEquals(1, unlock.cancelled)
        late(UnlockResult.SUCCEEDED)
        assertFalse(access.unlocked.value)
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
        access.requestOpen(TASK) { UnlockPrompt { throw IllegalStateException() } }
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
