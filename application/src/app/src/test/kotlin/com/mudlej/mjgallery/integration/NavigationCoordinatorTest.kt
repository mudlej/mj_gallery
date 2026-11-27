package com.mudlej.mjgallery.integration

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsPageRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsPageKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NavigationCoordinatorTest {
    @Test
    fun `durable stack is applied before dependent completion callback`() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = LatestNavigationCoordinator { true }
        val first = coordinator.request(NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))) {
            events += "completed:$it"
        }!!
        coordinator.persist(first) { events += "applied:${it.selectedRoot}" }
        assertEquals(listOf("applied:ALBUMS", "completed:true"), events)
    }

    @Test
    fun `coordinator returns only the last durably accepted stack for application`() = runBlocking {
        val writes = mutableListOf<NavigationRequest>()
        val coordinator = LatestNavigationCoordinator { request ->
            writes += request
            request.selectedRoot != RootDestination.FOLDERS
        }
        val appliedFallback = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val rejectedLatest = NavigationRequest(listOf(RootKey(RootDestination.FOLDERS)))
        val callbacks = mutableListOf<String>()

        val first = coordinator.request(appliedFallback) { callbacks += "fallback:$it" }!!
        coordinator.request(rejectedLatest) { callbacks += "latest:$it" }
        val outcome = coordinator.persist(first)

        assertEquals(listOf(appliedFallback, rejectedLatest), writes)
        assertEquals(appliedFallback, outcome.acceptedRequest)
        assertTrue(outcome.latestWriteFailed)
        assertEquals(listOf("latest:false", "fallback:true"), callbacks)
    }

    @Test
    fun `reversed suspend timing persists the newer navigation after the stale completion`() = runBlocking {
        val writes = mutableListOf<NavigationRequest>()
        val coordinator = LatestNavigationCoordinator { request ->
            writes += request
            true
        }
        val stale = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val latest = NavigationRequest(listOf(RootKey(RootDestination.FOLDERS)))

        val staleSubmission = coordinator.request(stale)!!
        assertEquals(stale, staleSubmission.request)
        assertNull(coordinator.request(latest))

        val outcome = coordinator.persist(staleSubmission)

        assertEquals(listOf(stale, latest), writes)
        assertEquals(latest, outcome.acceptedRequest)
        assertFalse(outcome.latestWriteFailed)
    }

    @Test
    fun `only the latest queued stack survives multiple rapid requests`() = runBlocking {
        val writes = mutableListOf<NavigationRequest>()
        val coordinator = LatestNavigationCoordinator { request ->
            writes += request
            true
        }
        val first = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val superseded = NavigationRequest(
            listOf(
                RootKey(RootDestination.ALBUMS),
                SettingsKey,
                SettingsPageKey(),
            ),
        )
        val latest = NavigationRequest(
            listOf(
                RootKey(RootDestination.ALBUMS),
                SettingsKey,
                AboutKey,
            ),
        )
        val firstSubmission = coordinator.request(first)!!
        assertSame(first, firstSubmission.request)
        assertNull(coordinator.request(superseded))
        assertNull(coordinator.request(latest))

        val outcome = coordinator.persist(firstSubmission)

        assertEquals(listOf(first, latest), writes)
        assertEquals(latest, outcome.acceptedRequest)
        assertFalse(outcome.latestWriteFailed)
    }

    @Test
    fun `a superseded failure is not reported as the latest result`() = runBlocking {
        val coordinator = LatestNavigationCoordinator { false }
        val stale = NavigationRequest(listOf(RootKey(RootDestination.TRASH)))
        val latest = NavigationRequest(listOf(RootKey(RootDestination.TIMELINE)))

        val staleSubmission = coordinator.request(stale)!!
        coordinator.request(latest)

        val outcome = coordinator.persist(staleSubmission)

        assertNull(outcome.acceptedRequest)
        assertTrue(outcome.latestWriteFailed)
    }

    @Test
    fun `result callback belongs to persisted final navigation and superseded request fails separately`() = runBlocking {
        val writes = ArrayDeque(listOf(true, false))
        val coordinator = LatestNavigationCoordinator { writes.removeFirst() }
        val results = mutableListOf<String>()
        val first = coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.ALBUMS))),
        ) { results += "first:$it" }!!
        coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.FOLDERS))),
        ) { results += "superseded:$it" }
        coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.TRASH))),
        ) { results += "final:$it" }

        assertEquals(listOf("superseded:false"), results)
        val outcome = coordinator.persist(first)

        assertEquals(
            listOf("superseded:false", "final:false", "first:true"),
            results,
        )
        assertEquals(NavigationRequest(listOf(RootKey(RootDestination.ALBUMS))), outcome.acceptedRequest)
        assertTrue(outcome.latestWriteFailed)
    }

    @Test
    fun `successful latest navigation fails older callback and completes latest callback`() = runBlocking {
        val coordinator = LatestNavigationCoordinator { true }
        val results = mutableListOf<String>()
        val first = coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.ALBUMS))),
        ) { results += "first:$it" }!!
        coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.FOLDERS))),
        ) { results += "latest:$it" }

        val outcome = coordinator.persist(first)

        assertEquals(listOf("first:false", "latest:true"), results)
        assertEquals(NavigationRequest(listOf(RootKey(RootDestination.FOLDERS))), outcome.acceptedRequest)
        assertFalse(outcome.latestWriteFailed)
    }

    @Test
    fun `callback reentrancy cannot overwrite the newest queued navigation`() = runBlocking {
        val writes = mutableListOf<NavigationRequest>()
        val coordinator = LatestNavigationCoordinator { request ->
            writes += request
            true
        }
        val firstRequest = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val supersededRequest = NavigationRequest(listOf(RootKey(RootDestination.FOLDERS)))
        val callbackRequest = NavigationRequest(listOf(RootKey(RootDestination.MEMORIES)))
        val outerRequest = NavigationRequest(listOf(RootKey(RootDestination.TRASH)))
        var reentered = false

        val first = coordinator.request(firstRequest)!!
        coordinator.request(supersededRequest) {
            if (!reentered) {
                reentered = true
                assertNull(coordinator.request(callbackRequest))
            }
        }
        coordinator.request(outerRequest)

        val outcome = coordinator.persist(first)

        assertEquals(listOf(firstRequest, callbackRequest), writes)
        assertEquals(callbackRequest, outcome.acceptedRequest)
    }

    @Test
    fun `cancelled drain fails admitted callbacks and permits a new drain`() = runBlocking {
        val writeStarted = CompletableDeferred<Unit>()
        val neverComplete = CompletableDeferred<Unit>()
        val coordinator = LatestNavigationCoordinator {
            writeStarted.complete(Unit)
            neverComplete.await()
            true
        }
        val callbacks = mutableListOf<String>()
        val first = coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.ALBUMS))),
        ) { callbacks += "first:$it" }!!
        coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.FOLDERS))),
        ) { callbacks += "pending:$it" }

        val drain = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.persist(first) }
        writeStarted.await()
        drain.cancelAndJoin()

        assertEquals(listOf("first:false", "pending:false"), callbacks)
        assertTrue(drain.isCancelled)
        assertTrue(
            coordinator.request(NavigationRequest(listOf(RootKey(RootDestination.TRASH)))) != null,
        )
    }

    @Test
    fun `write defect propagates after failing callbacks and releasing the drain`() {
        val callbacks = mutableListOf<Boolean>()
        val coordinator = LatestNavigationCoordinator { error("write defect") }
        val first = coordinator.request(
            NavigationRequest(listOf(RootKey(RootDestination.ALBUMS))),
            callbacks::add,
        )!!

        val failure = org.junit.jupiter.api.assertThrows<IllegalStateException> {
            runBlocking { coordinator.persist(first) }
        }

        assertEquals("write defect", failure.message)
        assertEquals(listOf(false), callbacks)
        assertTrue(
            coordinator.request(NavigationRequest(listOf(RootKey(RootDestination.TRASH)))) != null,
        )
    }

    @Test
    fun `restored navigation wins a recreation race over the cold start default`() {
        val savedStack: List<AppNavKey> = listOf(
            RootKey(RootDestination.ALBUMS),
            SettingsKey,
            AboutKey,
        )
        val restoredKeys = Json.decodeFromString<List<AppNavKey>>(
            Json.encodeToString(savedStack),
        )
        val restoredBackStack = mutableListOf<NavKey>().apply { addAll(restoredKeys) }

        val restored = reconcileRestoredNavigation(
            backStack = restoredBackStack,
            coldStart = AppPreferences(selectedRoot = RootDestination.FOLDERS),
        )

        assertEquals(NavigationRequest(restoredKeys), restored)
        assertEquals(restoredKeys, restoredBackStack)
    }

    @Test
    fun `cold start stack needs no restored navigation reconciliation`() {
        val preferences = AppPreferences(
            selectedRoot = RootDestination.MEMORIES,
            secondaryRoutes = listOf(
                SettingsRouteDescriptor,
                SettingsPageRouteDescriptor(SettingTarget.APP_LANGUAGE),
            ),
        )
        val root = RootKey(RootDestination.MEMORIES)
        val settings = SettingsKey
        val appearance = SettingsPageKey(SettingTarget.APP_LANGUAGE)
        val backStack = listOf<NavKey>(root, settings, appearance)

        val restored = reconcileRestoredNavigation(
            backStack = backStack,
            coldStart = preferences,
        )

        assertNull(restored)
        assertSame(root, backStack[0])
        assertSame(settings, backStack[1])
        assertSame(appearance, backStack[2])
    }

    @Test
    fun `album route preserves exact identity through navigation restoration`() {
        val album = AlbumId("card", "Pictures/Camera/")
        val keys: List<AppNavKey> = listOf(RootKey(RootDestination.ALBUMS), AlbumKey(album))
        val restored = Json.decodeFromString<List<AppNavKey>>(Json.encodeToString(keys))

        assertEquals(keys, restored)
        assertEquals(NavigationRequest(keys), NavigationRequest(restored))
    }
}
