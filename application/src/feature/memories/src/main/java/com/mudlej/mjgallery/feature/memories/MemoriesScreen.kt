package com.mudlej.mjgallery.feature.memories

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewRenderer
import java.time.LocalDate

const val MEMORIES_GRID_TEST_TAG = "memories-grid"

@Composable
fun MemoriesScreen(
    state: MemoriesScreenState,
    previewRenderer: PreviewRenderer,
    onOpenMemory: (MemoryCard, LocalDate) -> Unit,
    onRequestAccess: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onChooseAlbums: () -> Unit = {},
) {
    val chooseAlbums = stringResource(R.string.memories_choose_albums)
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = state is MemoriesScreenState.Ready,
        modifier = modifier,
        header = {
            MjTopAppBar(
                title = stringResource(R.string.memories_title),
                actions = {
                    MjTopAppBarIconButton(
                        glyph = MjIconGlyph.SETTINGS,
                        contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                        onClick = onOpenSettings,
                    )
                    MjOverflowMenu(listOf(MjOverflowItem(chooseAlbums, onClick = onChooseAlbums)), inTopAppBar = true)
                },
            )
        },
    ) { regionIndex, regionCount, bottomOverlayClearanceDp, regionModifier ->
        when (state) {
            MemoriesScreenState.Opening -> Box(regionModifier)
            MemoriesScreenState.Loading -> MjLoadingState(stringResource(R.string.memories_loading), regionModifier)
            MemoriesScreenState.PermissionRequired ->
                MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, onRequestAccess, regionModifier)
            MemoriesScreenState.Empty -> MjEmptyState(
                title = stringResource(R.string.memories_empty_title),
                message = stringResource(R.string.memories_empty_message),
                modifier = regionModifier,
                actionLabel = chooseAlbums,
                onAction = onChooseAlbums,
            )
            MemoriesScreenState.Unavailable ->
                MjErrorState(stringResource(R.string.memories_unavailable), onRetry, regionModifier)
            is MemoriesScreenState.Ready -> MemoryCardGrid(
                state = state,
                regionIndex = regionIndex,
                regionCount = regionCount,
                bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                renderer = previewRenderer,
                onOpenMemory = onOpenMemory,
                modifier = regionModifier,
            )
        }
    }
}

@Composable
private fun MemoryCardGrid(
    state: MemoriesScreenState.Ready,
    regionIndex: Int,
    regionCount: Int,
    bottomOverlayClearanceDp: Float,
    renderer: PreviewRenderer,
    onOpenMemory: (MemoryCard, LocalDate) -> Unit,
    modifier: Modifier,
) {
    val cards = remember(state.cards, regionIndex, regionCount) {
        state.cards.filterIndexed { index, _ -> index % regionCount == regionIndex }
    }
    val locale = LocalConfiguration.current.locales[0]
    val formats = remember(locale) { MemoryFormats(locale) }
    val grid = rememberLazyGridState()
    val leading = regionIndex == 0
    BoxWithConstraints(modifier) {
        val spec = remember(maxWidth) { memoryGridSpec(maxWidth.value) }
        LazyVerticalGrid(
            columns = GridCells.Fixed(spec.columns),
            state = grid,
            modifier = Modifier.fillMaxSize().testTag(MEMORIES_GRID_TEST_TAG),
            contentPadding = PaddingValues(
                start = MEMORY_GRID_SIDE_PADDING_DP.dp,
                top = if (leading) 0.dp else MEMORY_GRID_GAP_DP.dp,
                end = MEMORY_GRID_SIDE_PADDING_DP.dp,
                bottom = bottomOverlayClearanceDp.coerceAtLeast(MEMORY_GRID_GAP_DP).dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(MEMORY_GRID_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(MEMORY_GRID_GAP_DP.dp),
        ) {
            if (leading) {
                item(key = "today", span = { GridItemSpan(maxLineSpan) }, contentType = "today") {
                    Text(
                        text = stringResource(R.string.memories_on_this_day, formats.today(state.day.today)),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).semantics { heading() },
                    )
                }
            }
            items(count = cards.size, key = { cards[it].cohort.id }, contentType = { "card" }) { index ->
                val card = cards[index]
                MemoryCardView(
                    card = card,
                    labels = memoryCardLabels(card, formats),
                    height = spec.cardHeightDp.dp,
                    renderer = renderer,
                    onOpen = { onOpenMemory(card, state.day.today) },
                )
            }
        }
    }
}
