package com.mudlej.mjgallery

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals

internal class InstalledActivityFixture(
    private val ui: InstalledUiFixture,
    private val restorePreferences: Boolean,
    private val grantMediaManagement: Boolean = true,
) : AutoCloseable {
    private var scenario: ActivityScenario<MainActivity>? = null
    private var originalPreferences: AppPreferences? = null
    private var mediaManagementGrant: MediaManagementTestGrant? = null

    val state: Lifecycle.State
        get() = requireScenario().state

    fun launch() {
        if (grantMediaManagement && mediaManagementGrant == null) mediaManagementGrant = MediaManagementTestGrant()
        scenario?.let { runCatching { it.close() } }
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .setClass(ui.instrumentation.targetContext, MainActivity::class.java)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        scenario = ActivityScenario.launch(launcherIntent)
        awaitLifecycleResumed()
        ui.device.waitForIdle()
        if (restorePreferences && originalPreferences == null) {
            originalPreferences = currentPreferences()
            if (originalPreferences?.shareChoice != null) runBlocking {
                preferenceStore().updateShareChoice(null).onLeft { throw AssertionError("share choice reset was rejected: $it") }
            }
            if (originalPreferences?.cleanSharedVideos == true) runBlocking {
                preferenceStore().updateCleanSharedVideos(false).onLeft { throw AssertionError("video cleaning reset was rejected: $it") }
            }
        }
    }

    fun recreate() {
        val active = scenario
        if (active == null || active.state == Lifecycle.State.DESTROYED) {
            launch()
            return
        }
        awaitResumed()
        try {
            active.recreate()
        } catch (failure: IllegalStateException) {
            if (active.state != Lifecycle.State.DESTROYED) throw failure
            launch()
            return
        }
        awaitResumed()
    }

    fun awaitResumed() {
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        do {
            ui.device.waitForIdle()
            val active = scenario
            if (active?.state == Lifecycle.State.RESUMED && ui.device.currentPackageName == DEBUG_PACKAGE) return
            if (active?.state == Lifecycle.State.DESTROYED) {
                launch()
                return
            }
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Installed Activity did not settle in RESUMED after recreation; state=${scenario?.state}")
    }

    fun onActivity(action: (MainActivity) -> Unit) {
        val active = scenario
        if (active == null || active.state == Lifecycle.State.DESTROYED) launch()
        try {
            requireScenario().onActivity(action)
        } catch (failure: IllegalStateException) {
            if (requireScenario().state != Lifecycle.State.DESTROYED) throw failure
            launch()
            requireScenario().onActivity(action)
        }
    }

    fun preferenceStore(): PreferenceStore {
        val store = AtomicReference<PreferenceStore>()
        onActivity { store.set(it.preferenceStore) }
        return requireNotNull(store.get())
    }

    fun currentPreferences(): AppPreferences = runBlocking {
        when (val state = preferenceStore().state.first { it !is PreferenceLoadState.Loading }) {
            is PreferenceLoadState.Ready -> state.preferences
            is PreferenceLoadState.Failed -> throw AssertionError("Preference authority failed: ${state.failure}")
            PreferenceLoadState.Loading -> error("Filtered loading state")
        }
    }

    fun closeActivity() {
        scenario?.close()
        scenario = null
    }

    override fun close() {
        var failure: Throwable? = null
        try {
            val original = originalPreferences
            if (restorePreferences && original != null) {
                if (scenario == null || requireScenario().state != Lifecycle.State.RESUMED) {
                    closeActivity()
                    launch()
                }
                val store = preferenceStore()
                runBlocking {
                    withTimeout(CONTROL_TIMEOUT_MILLIS) {
                        store.updateNavigation(original.selectedRoot, original.secondaryRoutes)
                            .onLeft { throw AssertionError("navigation restoration was rejected: $it") }
                        store.updateLocale(original.locale)
                            .onLeft { throw AssertionError("locale restoration was rejected: $it") }
                        store.updateTheme(original.theme)
                            .onLeft { throw AssertionError("theme restoration was rejected: $it") }
                        store.updatePalette(original.palette)
                            .onLeft { throw AssertionError("palette restoration was rejected: $it") }
                        store.updateShareChoice(original.shareChoice)
                            .onLeft { throw AssertionError("share choice restoration was rejected: $it") }
                        store.updateCleanSharedVideos(original.cleanSharedVideos)
                            .onLeft { throw AssertionError("video cleaning restoration was rejected: $it") }
                        TimelineGridProfile.entries.forEach { profile ->
                            store.updateTimelineGridColumns(profile, original.timelineGridColumns(profile))
                                .onLeft { throw AssertionError("$profile grid restoration was rejected: $it") }
                        }
                    }
                }
            }
        } catch (caught: Throwable) {
            failure = caught
        }
        try {
            closeActivity()
        } catch (caught: Throwable) {
            if (failure == null) failure = caught else failure.addSuppressed(caught)
        }
        mediaManagementGrant?.close()
        mediaManagementGrant = null
        failure?.let { throw it }
    }

    private fun requireScenario(): ActivityScenario<MainActivity> =
        requireNotNull(scenario) { "Installed Activity fixture was not launched" }

    private fun awaitLifecycleResumed() {
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        do {
            if (scenario?.state == Lifecycle.State.RESUMED) return
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Installed Activity did not reach RESUMED; state=${scenario?.state}")
    }
}
