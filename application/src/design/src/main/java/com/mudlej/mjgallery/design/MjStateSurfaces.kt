package com.mudlej.mjgallery.design

import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal const val MJ_LOADING_REVEAL_DELAY_MS = 400L

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MjLoadingState(
    status: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onCancel: (() -> Unit)? = null,
    title: String? = stringResource(R.string.design_loading_title),
) {
    var revealed by remember { mutableStateOf(progress != null || onCancel != null) }
    LaunchedEffect(Unit) {
        delay(MJ_LOADING_REVEAL_DELAY_MS)
        revealed = true
    }
    if (!revealed) {
        Box(modifier.fillMaxSize())
        return
    }
    MjStateSurface(
        title = title,
        message = status,
        modifier = modifier,
        symbol = null,
        body = {
            if (progress == null) {
                ContainedLoadingIndicator(
                    modifier = Modifier
                        .size(72.dp)
                        .semantics { progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate },
                )
            } else {
                LinearWavyProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        actionLabel = onCancel?.let { stringResource(R.string.design_loading_cancel) },
        onAction = onCancel,
        primaryAction = false,
    )
}

@Composable
fun MjEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    MjStateSurface(title, message, modifier, MjStateSymbol.EMPTY, actionLabel = actionLabel, onAction = onAction)
}

enum class MjPermissionScope { IMAGES, VIDEOS, IMAGES_AND_VIDEOS }

@Composable
fun MjPermissionState(
    scope: MjPermissionScope,
    onRequestAccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = when (scope) {
        MjPermissionScope.IMAGES -> stringResource(R.string.design_permission_images)
        MjPermissionScope.VIDEOS -> stringResource(R.string.design_permission_videos)
        MjPermissionScope.IMAGES_AND_VIDEOS -> stringResource(R.string.design_permission_both)
    }
    MjStateSurface(
        title = stringResource(R.string.design_permission_title),
        message = message,
        modifier = modifier,
        symbol = MjStateSymbol.PERMISSION,
        actionLabel = stringResource(R.string.design_permission_action),
        onAction = onRequestAccess,
    )
}

@Composable
fun MjErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.design_error_title),
) {
    MjStateSurface(
        title = title,
        message = message,
        modifier = modifier,
        symbol = MjStateSymbol.ERROR,
        actionLabel = stringResource(R.string.design_retry),
        onAction = onRetry,
    )
}

private enum class MjStateSymbol { EMPTY, PERMISSION, ERROR }

@Composable
private fun MjStateSurface(
    title: String?,
    message: String,
    modifier: Modifier,
    symbol: MjStateSymbol?,
    body: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    primaryAction: Boolean = true,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(MjSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MjSpacing.md, Alignment.CenterVertically),
        ) {
            symbol?.let { StateArt(it) }
            title?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            body?.invoke()
            if (actionLabel != null && onAction != null) {
                if (primaryAction) {
                    Button(
                        onClick = onAction,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = MjSizes.preferredTouchTarget),
                        contentPadding = ButtonDefaults.contentPaddingFor(MjSizes.preferredTouchTarget),
                    ) {
                        Text(actionLabel, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    }
                } else {
                    OutlinedButton(
                        onClick = onAction,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget),
                    ) {
                        Text(actionLabel, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun StateArt(symbol: MjStateSymbol) {
    val scheme = MaterialTheme.colorScheme
    val error = symbol == MjStateSymbol.ERROR
    val base = when (symbol) {
        MjStateSymbol.EMPTY -> MjShape.COOKIE12
        MjStateSymbol.PERMISSION -> MjShape.CLOVER8
        MjStateSymbol.ERROR -> MjShape.SOFT_BURST
    }
    val accent = when (symbol) {
        MjStateSymbol.EMPTY -> MjShape.FLOWER
        MjStateSymbol.PERMISSION -> MjShape.GEM
        MjStateSymbol.ERROR -> MjShape.COOKIE4
    }
    Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(148.dp).background(if (error) scheme.errorContainer else scheme.primaryContainer, base.asShape()))
        Box(
            Modifier.align(Alignment.TopEnd).size(52.dp)
                .background(if (error) scheme.error else scheme.tertiaryContainer, accent.asShape()),
        )
        Box(Modifier.align(Alignment.BottomStart).padding(8.dp).size(28.dp).background(scheme.secondaryContainer, MjShape.CIRCLE.asShape()))
        Icon(
            imageVector = when (symbol) {
                MjStateSymbol.EMPTY -> Icons.Rounded.PhotoLibrary
                MjStateSymbol.PERMISSION -> Icons.Rounded.PermMedia
                MjStateSymbol.ERROR -> Icons.Rounded.ErrorOutline
            },
            contentDescription = null,
            modifier = Modifier.size(60.dp),
            tint = if (error) scheme.onErrorContainer else scheme.onPrimaryContainer,
        )
    }
}
