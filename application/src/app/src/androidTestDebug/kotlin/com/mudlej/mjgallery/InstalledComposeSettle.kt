package com.mudlej.mjgallery

import android.os.SystemClock
import android.view.ViewGroup
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.runBlocking

internal fun awaitResumedComposeSettled(timeoutMillis: Long = 10_000): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMillis
    while (true) {
        val settled = runBlocking(AndroidUiDispatcher.Main) {
            resumedComposeQuiet() && run { withFrameNanos { }; resumedComposeQuiet() }
        }
        if (settled) return true
        if (SystemClock.uptimeMillis() >= deadline) return false
        SystemClock.sleep(16)
    }
}

private fun resumedComposeQuiet(): Boolean {
    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).singleOrNull()
        ?: return false
    val recomposer = activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
        ?.findViewTreeCompositionContext() as? Recomposer ?: return false
    return !recomposer.hasPendingWork && !Snapshot.current.hasPendingChanges()
}
