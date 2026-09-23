package com.mudlej.mjgallery.integration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey

@Composable
internal fun rememberRetainedAppNavEntries(
    backStack: List<AppNavKey>,
    entryProvider: (AppNavKey) -> NavEntry<AppNavKey>,
    retainBrowseRoots: Boolean = false,
): List<NavEntry<AppNavKey>> {
    val saveableState = rememberSaveableStateHolderNavEntryDecorator<AppNavKey>()
    val viewModelStore = rememberViewModelStoreNavEntryDecorator<AppNavKey>()
    val decorators = remember(saveableState, viewModelStore) {
        listOf(saveableState, viewModelStore)
    }
    val secondaryKeys = backStack.drop(1)
    val entries = rememberDecoratedNavEntries(APP_ROOT_KEYS + secondaryKeys, decorators, entryProvider)
    val selectedRoot = backStack.first() as RootKey
    if (retainBrowseRoots) return entries.take(APP_ROOT_KEYS.size).filterIndexed { index, _ -> index != RootDestination.entries.indexOf(selectedRoot.destination) } +
        entries[RootDestination.entries.indexOf(selectedRoot.destination)] + entries.drop(APP_ROOT_KEYS.size)
    return listOf(entries[RootDestination.entries.indexOf(selectedRoot.destination)]) +
        entries.drop(APP_ROOT_KEYS.size)
}

private val APP_ROOT_KEYS = RootDestination.entries.map(::RootKey)
