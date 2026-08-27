package com.mudlej.mjgallery.integration

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsCategoryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsCategoryKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NavigationCoordinatorTest {
    @Test
    fun `reversed suspend timing persists the newer navigation after the stale completion`() {
        val coordinator = LatestNavigationCoordinator()
        val stale = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val latest = NavigationRequest(listOf(RootKey(RootDestination.FOLDERS)))

        assertEquals(stale, coordinator.request(stale))
        assertNull(coordinator.request(latest))

        val afterStaleCompletion = coordinator.complete(stale, succeeded = true)
        assertEquals(NavigationCompletion.Persist(latest), afterStaleCompletion)

        val finalCompletion = coordinator.complete(latest, succeeded = true)
        assertEquals(NavigationCompletion.Finished(latest, succeeded = true), finalCompletion)
    }

    @Test
    fun `only the latest queued stack survives multiple rapid requests`() {
        val coordinator = LatestNavigationCoordinator()
        val first = NavigationRequest(listOf(RootKey(RootDestination.ALBUMS)))
        val superseded = NavigationRequest(
            listOf(
                RootKey(RootDestination.ALBUMS),
                SettingsKey,
                SettingsCategoryKey(SettingsCategory.APPEARANCE),
            ),
        )
        val latest = NavigationRequest(
            listOf(
                RootKey(RootDestination.ALBUMS),
                SettingsKey,
                AboutKey,
            ),
        )
        assertSame(first, coordinator.request(first))
        assertNull(coordinator.request(superseded))
        assertNull(coordinator.request(latest))

        assertEquals(NavigationCompletion.Persist(latest), coordinator.complete(first, succeeded = true))
        val finished = coordinator.complete(latest, succeeded = true)
        assertEquals(NavigationCompletion.Finished(latest, succeeded = true), finished)
    }

    @Test
    fun `a superseded failure is not reported as the latest result`() {
        val coordinator = LatestNavigationCoordinator()
        val stale = NavigationRequest(listOf(RootKey(RootDestination.TRASH)))
        val latest = NavigationRequest(listOf(RootKey(RootDestination.TIMELINE)))

        coordinator.request(stale)
        coordinator.request(latest)

        assertEquals(NavigationCompletion.Persist(latest), coordinator.complete(stale, succeeded = false))
        val finished = coordinator.complete(latest, succeeded = false)
        assertTrue(finished is NavigationCompletion.Finished)
        finished as NavigationCompletion.Finished
        assertEquals(latest, finished.request)
        assertFalse(finished.succeeded)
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
                SettingsCategoryRouteDescriptor(
                    SettingsCategory.APPEARANCE,
                    SettingsTarget.APP_LANGUAGE,
                ),
            ),
        )
        val root = RootKey(RootDestination.MEMORIES)
        val settings = SettingsKey
        val category = SettingsCategoryKey(
            SettingsCategory.APPEARANCE,
            SettingsTarget.APP_LANGUAGE,
        )
        val backStack = listOf<NavKey>(root, settings, category)

        val restored = reconcileRestoredNavigation(
            backStack = backStack,
            coldStart = preferences,
        )

        assertNull(restored)
        assertSame(root, backStack[0])
        assertSame(settings, backStack[1])
        assertSame(category, backStack[2])
    }
}
