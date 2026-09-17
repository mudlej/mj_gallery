package com.mudlej.mjgallery

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.library.MediaPermissionGateway
import com.mudlej.mjgallery.library.RefreshTrigger

internal class LibraryForegroundRefresh(
    private val permissions: MediaPermissionGateway,
    private val refresh: (RefreshTrigger) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val gate = ForegroundRefreshGate(permissions.currentScope())
    private var lastResumed: Activity? = null

    override fun onActivityStarted(activity: Activity) = gate.started()

    override fun onActivityStopped(activity: Activity) = gate.stopped(activity.isChangingConfigurations)

    override fun onActivityResumed(activity: Activity) {
        val trigger = gate.resumed(permissions.currentScope(), lastResumed === activity)
        lastResumed = activity
        if (trigger != null) refresh(trigger)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (lastResumed === activity) lastResumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

internal class ForegroundRefreshGate(private var scope: MediaAccessScope) {
    private var startedActivities = 0
    private var returnedFromBackground = false

    fun started() { startedActivities++ }

    fun stopped(changingConfigurations: Boolean) {
        check(startedActivities > 0)
        startedActivities--
        if (startedActivities == 0 && !changingConfigurations) returnedFromBackground = true
    }

    fun resumed(currentScope: MediaAccessScope, sameActivity: Boolean): RefreshTrigger? {
        val accessChanged = scope != currentScope
        val reconcile = returnedFromBackground || accessChanged ||
            (sameActivity && currentScope.hasSelectedAccess)
        scope = currentScope
        returnedFromBackground = false
        return when {
            accessChanged -> RefreshTrigger.PERMISSION_RESULT
            reconcile -> RefreshTrigger.RESUME
            else -> null
        }
    }
}
