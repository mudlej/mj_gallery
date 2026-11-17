package com.mudlej.mjgallery.integration

import android.app.Activity
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UnlockResult { SUCCEEDED, CANCELLED, FAILED }

fun interface UnlockPrompt {
    fun show(onResult: (UnlockResult) -> Unit): () -> Unit
}

interface DeviceUnlock {
    fun isDeviceSecure(): Boolean
    fun prompt(activity: Activity): UnlockPrompt
}

@Singleton
class HiddenAccess @Inject constructor(private val unlock: DeviceUnlock) {
    private val unlockedState = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = unlockedState.asStateFlow()
    private val openState = MutableStateFlow(false)
    val openRequested: StateFlow<Boolean> = openState.asStateFlow()
    private var cancelPrompt: (() -> Unit)? = null
    private var prompting = false
    private var generation = 0L
    private val startedHosts = HashMap<Int, Int>()
    private var unlockTask: Int? = null

    fun requestOpen(activity: Activity) = requestOpen(activity.taskId) { unlock.prompt(activity) }

    internal fun requestOpen(task: Int, prompt: () -> UnlockPrompt) {
        if (prompting) return
        if (!unlocked.value) unlockTask = task
        if (unlocked.value || !unlock.isDeviceSecure()) return grant()
        prompting = true
        val token = ++generation
        val cancel = try {
            prompt().show { result ->
                if (token != generation || !prompting) return@show
                prompting = false
                cancelPrompt = null
                if (result == UnlockResult.SUCCEEDED) grant()
            }
        } catch (_: RuntimeException) {
            prompting = false
            null
        }
        if (prompting && token == generation) cancelPrompt = cancel
    }

    fun openConsumed() { openState.value = false }

    fun allows(collection: MediaCollection): Boolean =
        collection.membership !is MediaCollectionMembership.Hidden || unlocked.value

    fun hostStarted(task: Int) { startedHosts[task] = (startedHosts[task] ?: 0) + 1 }

    fun hostStopped(task: Int, changingConfigurations: Boolean) {
        val remaining = ((startedHosts[task] ?: 0) - 1).coerceAtLeast(0)
        if (remaining == 0) startedHosts -= task else startedHosts[task] = remaining
        if (remaining == 0 && !changingConfigurations && (task == unlockTask || startedHosts.isEmpty())) close()
    }

    fun close() {
        generation++
        prompting = false
        val cancel = cancelPrompt
        cancelPrompt = null
        openState.value = false
        unlockTask = null
        unlockedState.value = false
        cancel?.invoke()
    }

    private fun grant() {
        unlockedState.value = true
        openState.value = true
    }
}
