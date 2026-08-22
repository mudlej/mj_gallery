package com.mudlej.mjgallery.feature.memories

import android.text.BidiFormatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton

@Composable
fun <K : Any> MemoriesScreen(
    state: MemoriesState<K>,
    callbacks: MemoriesCallbacks<K>,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjLayoutBounds> = emptyList(),
    onBodyRegionsChanged: (List<MjLayoutBounds>) -> Unit = {},
) {
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = state.content is MemoriesContent.Ready,
        modifier = modifier,
        onBodyRegionsChanged = onBodyRegionsChanged,
        header = { MemoriesHeader(callbacks.onOpenSettings) },
    ) { regionIndex, regionCount, regionModifier ->
        MemoriesBody(state, callbacks, regionIndex, regionCount, regionModifier)
    }
}

@Composable
private fun MemoriesHeader(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MjTopAppBar(
        title = stringResource(R.string.memories_title),
        modifier = modifier,
        actions = {
            MjTopAppBarIconButton(
                glyph = MjIconGlyph.SETTINGS,
                contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                onClick = onOpenSettings,
            )
        },
    )
}

@Composable
private fun <K : Any> MemoriesBody(
    state: MemoriesState<K>,
    callbacks: MemoriesCallbacks<K>,
    regionIndex: Int,
    regionCount: Int,
    modifier: Modifier,
) {
    when (val content = state.content) {
        MemoriesContent.AuthorityUnavailable -> Unit
        is MemoriesContent.Loading -> MjLoadingState(
            status = isolate(content.status),
            progress = content.progress,
            modifier = modifier,
        )
        MemoriesContent.Empty -> MjEmptyState(
            title = stringResource(R.string.memories_empty_title),
            message = stringResource(R.string.memories_empty_message),
            modifier = modifier,
        )
        is MemoriesContent.PermissionRequired -> MjPermissionState(
            scope = content.scope,
            onRequestAccess = callbacks.onRequestPermission,
            modifier = modifier,
        )
        is MemoriesContent.Error -> MjErrorState(
            message = isolate(content.message),
            onRetry = callbacks.onRetry,
            modifier = modifier,
        )
        is MemoriesContent.Ready -> MemoryCards(
            cards = content.cards.filterIndexed { index, _ -> index % regionCount == regionIndex },
            callbacks = callbacks,
            modifier = modifier,
        )
    }
}


@Composable
private fun <K : Any> MemoryCards(
    cards: List<MemoryCard<K>>,
    callbacks: MemoriesCallbacks<K>,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(
            start = MjSpacing.md,
            top = MjSpacing.md,
            end = MjSpacing.md,
            bottom = MjSizes.reflowedNavigationHeight + MjSpacing.lg,
        ),
        verticalArrangement = Arrangement.spacedBy(MjSpacing.lg),
    ) {
        items(cards, key = { it.cohortId }) { card ->
            MemoryCard(card, callbacks)
        }
    }
}

@Composable
private fun <K : Any> MemoryCard(card: MemoryCard<K>, callbacks: MemoriesCallbacks<K>) {
    val seenDescription = stringResource(if (card.seen) R.string.memories_seen else R.string.memories_not_seen)
    Surface(
        onClick = { callbacks.onOpenMemory(card.cohortId, card.orderedMediaKeys.first()) },
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { stateDescription = seenDescription },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MjSpacing.xxs,
    ) {
        Column {
            MemoryMosaic(card, Modifier.fillMaxWidth().aspectRatio(1.6f))
            Row(
                modifier = Modifier.fillMaxWidth().padding(MjSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
                    Text(isolate(card.milestone), style = MaterialTheme.typography.titleLarge)
                    Text(isolate(card.exactDate), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(isolate(card.localizedItemCount), style = MaterialTheme.typography.labelLarge)
                    if (card.seen) {
                        Text(stringResource(R.string.memories_seen), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
                Text(
                    text = stringResource(R.string.memories_open),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(MjSpacing.sm),
                )
            }
        }
    }
}

@Composable
private fun <K : Any> MemoryMosaic(card: MemoryCard<K>, modifier: Modifier) {
    val previews = card.mosaicPreviews
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (previews.isEmpty()) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceVariant) {}
            val glyphColor = MaterialTheme.colorScheme.onSurfaceVariant
            Canvas(modifier = Modifier.size(MjSizes.preferredTouchTarget)) {
                val stroke = size.minDimension / 12f
                drawCircle(glyphColor, size.minDimension * .32f, style = Stroke(stroke))
                drawLine(glyphColor, Offset(size.width * .3f, size.height * .7f),
                    Offset(size.width * .7f, size.height * .3f), stroke)
            }
        } else if (previews.size == 1) {
            Image(previews.first(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(MjSizes.gridGap)) {
                previews.chunked(2).forEach { rowImages ->
                    Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(MjSizes.gridGap)) {
                        rowImages.forEach { image ->
                            Image(image, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.weight(1f).fillMaxSize())
                        }
                        if (rowImages.size == 1) Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
