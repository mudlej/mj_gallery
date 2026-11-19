package com.mudlej.mjgallery.feature.memories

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
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun MemoriesDayEffect(
    context: Context,
    lifecycle: Lifecycle,
    onDayChanged: (LocalDate, ZoneId) -> Unit,
    zone: () -> ZoneId = ZoneId::systemDefault,
) {
    val currentZone by rememberUpdatedState(zone)
    val currentOnChanged by rememberUpdatedState(onDayChanged)
    DisposableEffect(context, lifecycle) {
        fun publish() {
            val now = currentZone()
            currentOnChanged(LocalDate.now(now), now)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = publish()
        }
        var registered = false
        fun stop() {
            if (registered) context.unregisterReceiver(receiver)
            registered = false
        }
        fun start() {
            if (!registered) {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_DATE_CHANGED)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            }
            publish()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> publish()
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }
}
