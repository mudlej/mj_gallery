package com.mudlej.mjgallery.design

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

enum class MessageLength(val millis: Int) { SHORT(3_000), MEDIUM(5_000), LONG(8_000) }

interface TimedSnackbarVisuals : SnackbarVisuals {
    val length: MessageLength
    override val duration: SnackbarDuration get() = SnackbarDuration.Indefinite
}

private class TimedMessage(
    override val message: String,
    override val actionLabel: String?,
    override val withDismissAction: Boolean,
    override val length: MessageLength,
) : TimedSnackbarVisuals

suspend fun SnackbarHostState.show(
    message: String,
    length: MessageLength,
    actionLabel: String? = null,
    withDismissAction: Boolean = false,
): SnackbarResult = showSnackbar(TimedMessage(message, actionLabel, withDismissAction, length))

@Composable
fun MjSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val current = state.currentSnackbarData
    LaunchedEffect(current) {
        val data = current ?: return@LaunchedEffect
        val length = (data.visuals as? TimedSnackbarVisuals)?.length ?: return@LaunchedEffect
        val controls = data.visuals.actionLabel != null || data.visuals.withDismissAction
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or (if (controls) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0)
        delay((accessibility?.getRecommendedTimeoutMillis(length.millis, flags) ?: length.millis).toLong())
        data.dismiss()
    }
    SnackbarHost(state, modifier)
}
