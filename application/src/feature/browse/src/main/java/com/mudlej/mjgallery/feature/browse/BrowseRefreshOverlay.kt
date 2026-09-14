package com.mudlej.mjgallery.feature.browse

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowseRefreshOverlay(
    refreshing: Boolean,
    modifier: Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    Box(modifier) {
        content(Modifier.fillMaxSize())
        if (refreshing) {
            val pulse = rememberInfiniteTransition(label = "library-refresh").animateFloat(
                initialValue = 1f,
                targetValue = 0.55f,
                animationSpec = infiniteRepeatable(tween(1_800), RepeatMode.Reverse),
                label = "refresh-glow-strength",
            )
            val color = MaterialTheme.colorScheme.primary
            val description = stringResource(R.string.browse_library_refreshing)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .testTag("browse-refresh-glow")
                    .graphicsLayer { alpha = pulse.value }
                    .background(Brush.verticalGradient(
                        0f to color.copy(alpha = 0.24f),
                        0.4f to color.copy(alpha = 0.08f),
                        1f to color.copy(alpha = 0f),
                    ))
                    .semantics {
                        contentDescription = description
                        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                    },
            )
        }
    }
}
