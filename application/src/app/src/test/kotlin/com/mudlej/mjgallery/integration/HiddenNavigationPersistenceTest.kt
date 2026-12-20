package com.mudlej.mjgallery.integration

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.HiddenRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.preferences.AppPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HiddenNavigationPersistenceTest {
    @Test fun hiddenIsNeverSavedAsTheDestination() {
        val request = NavigationRequest(listOf(RootKey(RootDestination.TRASH), HiddenKey))
        assertEquals(listOf(HiddenRouteDescriptor), request.secondaryRoutes)
        assertEquals(emptyList<Any>(), request.savedRoutes)
        assertEquals(RootDestination.TRASH, request.selectedRoot)
    }

    @Test fun otherDestinationsAreSavedUnchanged() {
        val request = NavigationRequest(listOf(RootKey(RootDestination.TIMELINE), SettingsKey))
        assertEquals(listOf(SettingsRouteDescriptor), request.savedRoutes)
    }

    @Test fun aSavedHiddenDestinationIsNeverRestored() {
        val saved = AppPreferences(selectedRoot = RootDestination.TRASH, secondaryRoutes = listOf(HiddenRouteDescriptor))
        assertEquals(listOf(RootKey(RootDestination.TRASH)), saved.restoredNavigationKeys())
        val settings = AppPreferences(selectedRoot = RootDestination.TIMELINE, secondaryRoutes = listOf(SettingsRouteDescriptor))
        assertEquals(listOf(RootKey(RootDestination.TIMELINE), SettingsKey), settings.restoredNavigationKeys())
    }

    @Test fun aRestoredHiddenStackAlreadyMatchesTheSavedRoutes() {
        val saved = AppPreferences(selectedRoot = RootDestination.TRASH)
        val restored = listOf<NavKey>(RootKey(RootDestination.TRASH), HiddenKey)
        assertNull(reconcileRestoredNavigation(restored, saved))
        assertTrue(sameSavedNavigation(restored, saved.launchNavigationKeys(freshLaunch = false)))
    }

    @Test fun aRestoredStackWithARealDifferenceStillReconciles() {
        val saved = AppPreferences(selectedRoot = RootDestination.TIMELINE)
        val restored = listOf<NavKey>(RootKey(RootDestination.TIMELINE), SettingsKey)
        val request = requireNotNull(reconcileRestoredNavigation(restored, saved))
        assertEquals(restored, request.stack)
        assertEquals(listOf(SettingsRouteDescriptor), request.savedRoutes)
        assertFalse(sameSavedNavigation(restored, saved.launchNavigationKeys(freshLaunch = false)))
    }
}
