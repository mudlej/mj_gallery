package com.mudlej.mjgallery.feature.browse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.time.ZoneId

@Composable
internal fun TimelineTimeZoneEffect(
    context: Context,
    lifecycle: Lifecycle,
    onTimeZoneChanged: (String) -> Unit,
    timeZoneId: () -> String = { ZoneId.systemDefault().id },
) {
    val currentZone by rememberUpdatedState(timeZoneId)
    val currentOnChanged by rememberUpdatedState(onTimeZoneChanged)
    DisposableEffect(context, lifecycle) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) currentOnChanged(currentZone())
            }
        }
        var registered = false
        fun stop() {
            if (registered) context.unregisterReceiver(receiver)
            registered = false
        }
        fun start() {
            if (!registered) {
                ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            }
            currentOnChanged(currentZone())
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> currentOnChanged(currentZone())
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
}
