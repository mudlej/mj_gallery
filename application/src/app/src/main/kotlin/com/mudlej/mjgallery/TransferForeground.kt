package com.mudlej.mjgallery

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.mudlej.mjgallery.library.MediaTransferCoordinator

internal class TransferForeground(private val transfers: MediaTransferCoordinator) : Application.ActivityLifecycleCallbacks {
    private var started = 0
    override fun onActivityStarted(activity: Activity) { started++; transfers.setForeground(true) }
    override fun onActivityStopped(activity: Activity) {
        started--
        if (started == 0 && !activity.isChangingConfigurations) transfers.setForeground(false)
    }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
