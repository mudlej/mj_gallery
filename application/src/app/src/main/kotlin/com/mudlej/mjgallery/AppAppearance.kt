package com.mudlej.mjgallery

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Singleton
class AppAppearance @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: PreferenceStore,
) : Application.ActivityLifecycleCallbacks {
    @Volatile var latest: AppPreferences? = null
        private set
    private var started = 0
    private var applied: AppTheme? = null

    fun start(scope: CoroutineScope) {
        scope.launch {
            preferences.state.collect { state ->
                val next = (state as? PreferenceLoadState.Ready)?.preferences ?: return@collect
                val previous = latest?.theme
                latest = next
                if (previous != null && previous != next.theme && next.theme == AppTheme.SYSTEM) applyNightMode()
            }
        }
    }

    override fun onActivityStarted(activity: Activity) { started++ }
    override fun onActivityStopped(activity: Activity) {
        started--
        if (started == 0) applyNightMode()
    }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    @Synchronized
    private fun applyNightMode() {
        val theme = latest?.theme ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || theme == applied) return
        applied = theme
        context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(applicationNightMode(theme))
    }
}

internal fun applicationNightMode(theme: AppTheme): Int = when (theme) {
    AppTheme.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
    AppTheme.LIGHT -> UiModeManager.MODE_NIGHT_NO
    AppTheme.DARK -> UiModeManager.MODE_NIGHT_YES
}
