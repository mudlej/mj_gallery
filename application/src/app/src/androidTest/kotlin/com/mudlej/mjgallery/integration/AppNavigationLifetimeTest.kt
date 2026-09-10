package com.mudlej.mjgallery.integration

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsKey
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppNavigationLifetimeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun fixedRootsRetainHiltOwnersAcrossReturnAndRecreationWhileSystemPopClearsSecondary() {
        val stack = mutableStateListOf<AppNavKey>(RootKey(RootDestination.TIMELINE))
        val visible = AtomicReference<EntryProbeViewModel>()
        val roots = ConcurrentHashMap<RootDestination, EntryProbeViewModel>()
        fun install(activity: MainActivity) {
            activity.setContent {
                val provider = androidx.navigation3.runtime.entryProvider<AppNavKey> {
                    entry<RootKey> {
                        val model = hiltEntryViewModel<EntryProbeViewModel>(activity)
                        SideEffect {
                            roots[it.destination] = model
                            visible.set(model)
                        }
                        Text("root:${it.destination}:${model.savedValue}")
                    }
                    entry<SettingsKey> {
                        val model = hiltEntryViewModel<EntryProbeViewModel>(activity)
                        SideEffect { visible.set(model) }
                        Text("settings:${model.savedValue}")
                    }
                }
                val entries = rememberRetainedAppNavEntries(stack, provider)
                androidx.navigation3.ui.NavDisplay(entries = entries, onBack = { stack.removeLastOrNull() })
            }
        }
        compose.activityRule.scenario.onActivity(::install)

        compose.waitUntil { visible.get() != null }
        val timeline = visible.get().also { it.savedValue = 7 }
        compose.runOnIdle { stack[0] = RootKey(RootDestination.TIMELINE) }
        compose.waitForIdle()
        assertSame(timeline, visible.get())

        RootDestination.entries.drop(1).forEachIndexed { index, destination ->
            compose.runOnIdle { stack[0] = RootKey(destination) }
            compose.waitUntil { roots[destination] === visible.get() }
            val root = visible.get().also { it.savedValue = index + 20 }
            compose.runOnIdle { stack[0] = RootKey(RootDestination.TIMELINE) }
            compose.waitUntil { visible.get() === timeline }
            compose.runOnIdle { stack[0] = RootKey(destination) }
            compose.waitUntil { visible.get() === root }
            assertEquals(index + 20, visible.get().savedValue)
        }
        compose.runOnIdle { stack[0] = RootKey(RootDestination.TIMELINE) }
        compose.waitUntil { visible.get() === timeline }
        assertEquals(7, visible.get().savedValue)

        compose.runOnIdle { stack.add(SettingsKey) }
        compose.waitUntil { visible.get() !== timeline }
        val firstSettings = visible.get().also { it.savedValue = 11 }
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity(::install)
        compose.waitUntil { visible.get() === firstSettings }
        assertEquals(11, visible.get().savedValue)

        Espresso.pressBack()
        compose.waitUntil { visible.get() === timeline }
        compose.runOnIdle { stack.add(SettingsKey) }
        compose.waitUntil { visible.get() !== timeline && visible.get() !== firstSettings }
        assertNotSame(firstSettings, visible.get())
        assertEquals(0, visible.get().savedValue)
    }

    @Test
    fun legacyActivitySavedStateDefaultsEnterTheRetainedHiltRootEntryNamespace() {
        val stack = mutableStateListOf<AppNavKey>(RootKey(RootDestination.TIMELINE))
        val rootModel = AtomicReference<EntryProbeViewModel>()
        val legacyModel = AtomicReference<EntryProbeViewModel>()
        fun install(activity: MainActivity, seedLegacy: Boolean) {
            val legacy = ViewModelProvider(
                activity,
                activity.defaultViewModelProviderFactory,
            )[LEGACY_ACTIVITY_KEY, EntryProbeViewModel::class.java]
            if (seedLegacy) legacy.savedValue = 73
            legacyModel.set(legacy)
            activity.setContent {
                val provider = androidx.navigation3.runtime.entryProvider<AppNavKey> {
                    entry<RootKey> {
                        val model = hiltEntryViewModel<EntryProbeViewModel>(
                            activity = activity,
                            key = ROOT_ENTRY_KEY,
                            defaultArgs = Bundle().apply { putInt("proof", legacy.savedValue) },
                        )
                        SideEffect { rootModel.set(model) }
                        Text("migrated:${model.savedValue}")
                    }
                }
                androidx.navigation3.ui.NavDisplay(
                    entries = rememberRetainedAppNavEntries(stack, provider),
                    onBack = {},
                )
            }
        }
        compose.activityRule.scenario.onActivity { install(it, seedLegacy = true) }

        compose.waitUntil { rootModel.get() != null }
        assertNotSame(legacyModel.get(), rootModel.get())
        assertEquals(73, rootModel.get().savedValue)
        val retainedRoot = rootModel.get()
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { install(it, seedLegacy = false) }
        compose.waitUntil { rootModel.get() === retainedRoot }
        assertEquals(73, rootModel.get().savedValue)
    }

}

@HiltViewModel
class EntryProbeViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    var savedValue: Int
        get() = savedStateHandle["proof"] ?: 0
        set(value) { savedStateHandle["proof"] = value }
}

@Composable
private inline fun <reified Model : ViewModel> hiltEntryViewModel(
    activity: ComponentActivity,
    key: String? = null,
    defaultArgs: Bundle? = null,
): Model {
    val owner = checkNotNull(LocalViewModelStoreOwner.current)
    val extrasOwner = owner as HasDefaultViewModelProviderFactory
    val extras = MutableCreationExtras(extrasOwner.defaultViewModelCreationExtras).apply {
        if (defaultArgs != null) this[DEFAULT_ARGS_KEY] = defaultArgs
    }
    return viewModel(
        key = key,
        factory = activity.defaultViewModelProviderFactory,
        extras = extras,
    )
}

private const val LEGACY_ACTIVITY_KEY =
    "androidx.lifecycle.ViewModelProvider.DefaultKey:com.mudlej.mjgallery.integration.TimelineViewModel"
private const val ROOT_ENTRY_KEY = "mj.timeline.root.TimelineViewModel"
