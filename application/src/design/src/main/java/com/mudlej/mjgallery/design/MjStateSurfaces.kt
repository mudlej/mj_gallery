package com.mudlej.mjgallery.design

import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun MjLoadingState(
    status: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onCancel: (() -> Unit)? = null,
) {
    MjStateSurface(
        title = stringResource(R.string.design_loading_title),
        message = status,
        modifier = modifier,
        symbol = MjStateSymbol.LOADING,
        body = {
            if (progress == null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(MjSizes.preferredTouchTarget)
                        .semantics { progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate },
                )
            } else {
                LinearProgressIndicator(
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

private enum class MjStateSymbol { LOADING, EMPTY, PERMISSION, ERROR }

@Composable
private fun MjStateSurface(
    title: String,
    message: String,
    modifier: Modifier,
    symbol: MjStateSymbol,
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
            StateSymbol(symbol, MaterialTheme.colorScheme.primary)
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            body?.invoke()
            if (actionLabel != null && onAction != null) {
                if (primaryAction) {
                    Button(onClick = onAction, modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget)) {
                        Text(actionLabel)
                    }
                } else {
                    OutlinedButton(onClick = onAction, modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget)) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun StateSymbol(symbol: MjStateSymbol, color: Color) {
    Canvas(modifier = Modifier.size(MjSpacing.xxl)) {
        val stroke = size.minDimension / 12f
        when (symbol) {
            MjStateSymbol.LOADING -> drawArc(color, 30f, 280f, false, style = Stroke(stroke))
            MjStateSymbol.EMPTY -> {
                drawCircle(color, radius = size.minDimension * .36f, style = Stroke(stroke))
                drawLine(color, center.copy(y = size.height * .38f), center.copy(y = size.height * .58f), stroke)
                drawCircle(color, radius = stroke / 2f, center = center.copy(y = size.height * .7f))
            }
            MjStateSymbol.PERMISSION -> {
                drawCircle(color, radius = size.minDimension * .2f, center = center.copy(y = size.height * .33f), style = Stroke(stroke))
                drawArc(color, 205f, 130f, false, topLeft = center.copy(x = size.width * .22f, y = size.height * .48f),
                    size = androidx.compose.ui.geometry.Size(size.width * .56f, size.height * .38f), style = Stroke(stroke))
            }
            MjStateSymbol.ERROR -> {
                drawCircle(color, radius = size.minDimension * .36f, style = Stroke(stroke))
                drawLine(color, center.copy(y = size.height * .3f), center.copy(y = size.height * .58f), stroke)
                drawCircle(color, radius = stroke / 2f, center = center.copy(y = size.height * .7f))
            }
        }
    }
}
