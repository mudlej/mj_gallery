package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsKey
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NavigationTransitionOwnerTest {
    private val timeline = RootKey(RootDestination.TIMELINE)
    private val settings = listOf(timeline, SettingsKey)

    @Test fun `cancelled predictive Back discards pushes admitted against the revealed parent`() {
        val fixture = Fixture(settings)
        val id = fixture.owner.beginPredictive()!!
        fixture.owner.push(SettingsKey)
        fixture.owner.endPredictive(id, committed = false)
        fixture.owner.animationFinished(id)
        fixture.owner.compositionApplied(settings)

        assertEquals(settings, fixture.owner.state.shown)
        assertNull(fixture.owner.state.queuedPush)
        assertTrue(fixture.requests.isEmpty())
        fixture.owner.push(AboutKey)
        assertEquals(settings + AboutKey, fixture.requests.single().first.stack)
    }

    @Test fun `successful pop waits for entry removal before reopening the same route`() {
        val fixture = Fixture(settings)
        fixture.owner.popTo(0)
        val id = fixture.owner.state.transition!!.id
        fixture.owner.push(SettingsKey)
        fixture.owner.animationFinished(id)
        assertEquals(listOf(timeline), fixture.requests.single().first.stack)
        fixture.complete(true)
        assertEquals(1, fixture.requests.size)
        fixture.owner.compositionApplied(settings)
        assertEquals(1, fixture.requests.size)
        fixture.owner.compositionApplied(listOf(timeline))
        assertEquals(settings, fixture.requests.last().first.stack)
        assertEquals(2, fixture.requests.size)
    }

    @Test fun `a newer tab request invalidates a settling swipe before persistence completes`() {
        val fixture = Fixture(listOf(timeline))
        val id = fixture.owner.beginSwipe()!!
        fixture.owner.releaseSwipe(id, RootDestination.ALBUMS)
        fixture.owner.selectRoot(RootDestination.TRASH)
        fixture.owner.animationFinished(id)

        assertEquals(RootDestination.TRASH, fixture.requests.single().first.selectedRoot)
        fixture.complete(true)
        fixture.owner.animationFinished(id)
        assertEquals(listOf(RootKey(RootDestination.TRASH)), fixture.owner.state.shown)
    }

    @Test fun `tapping the current root cancels a swipe away from it`() {
        val fixture = Fixture(listOf(timeline))
        val id = fixture.owner.beginSwipe()!!
        fixture.owner.releaseSwipe(id, RootDestination.ALBUMS)
        fixture.owner.selectRoot(RootDestination.TIMELINE)
        fixture.owner.animationFinished(id)
        fixture.complete(true)
        assertEquals(listOf(timeline), fixture.owner.state.shown)
        assertNull(fixture.owner.state.transition)
    }

    @Test fun `a finger catches a settling swipe and can carry it the other way`() {
        val fixture = Fixture(listOf(RootKey(RootDestination.ALBUMS)))
        val id = fixture.owner.beginSwipe()!!
        fixture.owner.releaseSwipe(id, RootDestination.FOLDERS)
        assertFalse(fixture.owner.regrabSwipe(id + 1))
        assertTrue(fixture.owner.regrabSwipe(id))
        assertEquals(NavigationPhase.DRAGGING, fixture.owner.state.transition!!.phase)
        assertEquals(fixture.owner.state.transition!!.from, fixture.owner.state.transition!!.to)
        assertFalse(fixture.owner.regrabSwipe(id))
        assertTrue(fixture.owner.releaseSwipe(id, RootDestination.TIMELINE))
        fixture.owner.animationFinished(id)
        assertEquals(RootDestination.TIMELINE, fixture.requests.single().first.selectedRoot)
        assertFalse(fixture.owner.regrabSwipe(id))
    }

    @Test fun `pop write failure restores the committed route and rejects its dependent push`() {
        val fixture = Fixture(settings)
        val completed = mutableListOf<Boolean>()
        fixture.owner.popTo(0, completed::add)
        val id = fixture.owner.state.transition!!.id
        fixture.owner.push(SettingsKey)
        fixture.owner.animationFinished(id)
        fixture.complete(false)
        fixture.owner.compositionApplied(settings)
        assertEquals(settings, fixture.owner.state.shown)
        assertEquals(listOf(false), completed)
        assertEquals(1, fixture.requests.size)
    }

    @Test fun `superseding a pop fails its callback once and ignores its late completion`() {
        val fixture = Fixture(settings + AboutKey)
        val completed = mutableListOf<Boolean>()
        fixture.owner.popTo(1, completed::add)
        val old = fixture.owner.state.transition!!.id
        fixture.owner.popTo(0)
        val latest = fixture.owner.state.transition!!.id
        fixture.owner.animationFinished(old)
        assertTrue(fixture.requests.isEmpty())
        fixture.owner.animationFinished(latest)
        assertEquals(listOf(timeline), fixture.requests.single().first.stack)
        assertEquals(listOf(false), completed)
    }

    @Test fun `root reselection is a no-op and Back at a root cannot create root history`() {
        val fixture = Fixture(listOf(timeline))
        fixture.owner.selectRoot(RootDestination.TIMELINE)
        val completed = mutableListOf<Boolean>()
        fixture.owner.popTo(-1, completed::add)
        assertTrue(fixture.requests.isEmpty())
        assertEquals(listOf(false), completed)
        assertNull(fixture.owner.beginPredictive())
    }

    @Test fun `a push during swipe settlement wins and uses the still visible root`() {
        val fixture = Fixture(listOf(timeline))
        val id = fixture.owner.beginSwipe()!!
        fixture.owner.releaseSwipe(id, RootDestination.ALBUMS)
        fixture.owner.push(SettingsKey)
        fixture.owner.animationFinished(id)
        assertEquals(settings, fixture.requests.single().first.stack)
    }

    @Test fun `a created folder is not pushed onto a stack the user already left`() {
        val folders = RootKey(RootDestination.FOLDERS)
        val dcim = FolderKey(FolderId("external_primary", "DCIM/"))
        val fixture = Fixture(listOf(folders, dcim))
        fixture.owner.popTo(0)
        fixture.owner.animationFinished(fixture.owner.state.transition!!.id)
        fixture.complete(true)
        fixture.owner.compositionApplied(listOf(folders))
        fixture.owner.push(FolderKey(FolderId("external_primary", "DCIM/New/")))
        assertEquals(1, fixture.requests.size)
        assertEquals(listOf(folders), fixture.owner.state.shown)
    }

    @Test fun `Back while a push is persisting is not overridden by that push`() {
        val fixture = Fixture(settings)
        val completed = mutableListOf<Boolean>()
        fixture.owner.push(AboutKey)
        fixture.owner.popTo(0, completed::add)
        val pop = fixture.owner.state.transition!!.id
        fixture.complete(true)
        assertEquals(listOf(timeline), fixture.owner.state.shown)
        fixture.owner.animationFinished(pop)
        assertEquals(listOf(timeline), fixture.requests.last().first.stack)
        fixture.complete(true)
        assertEquals(listOf(true), completed)
        assertEquals(listOf(timeline), fixture.owner.state.committed)
    }

    @Test fun `a root tap during a pop back to a root is honoured`() {
        val fixture = Fixture(settings)
        fixture.owner.popTo(0)
        fixture.owner.selectRoot(RootDestination.ALBUMS)
        assertEquals(RootDestination.ALBUMS, fixture.requests.single().first.selectedRoot)
    }

    @Test fun `a push right after a swipe settles waits for the new root instead of flashing the old one`() {
        val albums = RootKey(RootDestination.ALBUMS)
        val fixture = Fixture(listOf(timeline))
        val id = fixture.owner.beginSwipe()!!
        fixture.owner.releaseSwipe(id, RootDestination.ALBUMS)
        fixture.owner.animationFinished(id)
        fixture.owner.push(SettingsKey)
        assertEquals(listOf(albums), fixture.owner.state.shown)
        fixture.complete(true)
        fixture.owner.compositionApplied(listOf(albums))
        assertEquals(listOf(albums, SettingsKey), fixture.requests.last().first.stack)
    }

    private class Fixture(initial: List<AppNavKey>) {
        val requests = mutableListOf<Pair<NavigationRequest, (Boolean) -> Unit>>()
        val owner = NavigationTransitionOwner(initial) { request, completed -> requests += request to completed }
        fun complete(accepted: Boolean) {
            val (request, completed) = requests.last()
            if (accepted) owner.accept(request.stack)
            completed(accepted)
        }
    }
}
