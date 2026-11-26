package com.mudlej.mjgallery.feature.memories

import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.MjHeaderSettle
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLargeHeader
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.design.mjLargeHeaderHeight
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewRenderer
import java.time.LocalDate

const val MEMORIES_GRID_TEST_TAG = "memories-grid"
private val HeaderGridGap = 4.dp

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
    val title = stringResource(R.string.memories_title)
    val headerScroll = key(state is MemoriesScreenState.Ready) { rememberMjHeaderScroll() }
    val locale = LocalConfiguration.current.locales[0]
    val formats = remember(locale) { MemoryFormats(locale) }
    val onThisDay = (state as? MemoriesScreenState.Ready)
        ?.let { stringResource(R.string.memories_on_this_day, formats.today(it.day.today)) }
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = state is MemoriesScreenState.Ready,
        modifier = modifier,
        header = {
            MjTopAppBar(
                title = title,
                collapsed = headerScroll::collapsed,
                actions = {
                    MjTopAppBarIconButton(
                        glyph = MjIconGlyph.SETTINGS,
                        contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                        onClick = onOpenSettings,
                    )
                    MjOverflowMenu(listOf(MjOverflowItem(chooseAlbums, icon = Icons.Rounded.PhotoLibrary, onClick = onChooseAlbums)), inTopAppBar = true)
                },
            )
        },
    ) { regionIndex, regionCount, bottomOverlayClearanceDp, regionModifier ->
        val leading = regionIndex == 0
        Box(regionModifier) {
            val below = Modifier.fillMaxSize().padding(top = if (leading) mjLargeHeaderHeight() else 0.dp)
            when (state) {
                MemoriesScreenState.Opening -> Unit
                MemoriesScreenState.Loading -> MjLoadingState(stringResource(R.string.memories_loading), below)
                MemoriesScreenState.PermissionRequired ->
                    MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, onRequestAccess, below)
                MemoriesScreenState.Empty -> MjEmptyState(
                    title = stringResource(R.string.memories_empty_title),
                    message = stringResource(R.string.memories_empty_message),
                    modifier = below,
                    actionLabel = chooseAlbums,
                    onAction = onChooseAlbums,
                )
                MemoriesScreenState.Unavailable ->
                    MjErrorState(stringResource(R.string.memories_unavailable), onRetry, below)
                is MemoriesScreenState.Ready -> MemoryCardGrid(
                    state = state,
                    formats = formats,
                    regionIndex = regionIndex,
                    regionCount = regionCount,
                    bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                    renderer = previewRenderer,
                    onOpenMemory = onOpenMemory,
                    headerScroll = headerScroll.takeIf { leading },
                )
            }
            if (leading) MemoriesHeader(title, onThisDay, headerScroll)
        }
    }
}

@Composable
private fun MemoryCardGrid(
    state: MemoriesScreenState.Ready,
    formats: MemoryFormats,
    regionIndex: Int,
    regionCount: Int,
    bottomOverlayClearanceDp: Float,
    renderer: PreviewRenderer,
    onOpenMemory: (MemoryCard, LocalDate) -> Unit,
    headerScroll: MjHeaderScroll?,
) {
    val cards = remember(state.cards, regionIndex, regionCount) {
        state.cards.filterIndexed { index, _ -> index % regionCount == regionIndex }
    }
    val grid = rememberLazyGridState()
    MjHeaderSettle(headerScroll, grid)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spec = remember(maxWidth) { memoryGridSpec(maxWidth.value) }
        LazyVerticalGrid(
            columns = GridCells.Fixed(spec.columns),
            state = grid,
            modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll).testTag(MEMORIES_GRID_TEST_TAG),
            contentPadding = PaddingValues(
                start = MEMORY_GRID_SIDE_PADDING_DP.dp,
                top = if (headerScroll != null) HeaderGridGap else MEMORY_GRID_GAP_DP.dp,
                end = MEMORY_GRID_SIDE_PADDING_DP.dp,
                bottom = bottomOverlayClearanceDp.coerceAtLeast(MEMORY_GRID_GAP_DP).dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(MEMORY_GRID_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(MEMORY_GRID_GAP_DP.dp),
        ) {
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

@Composable
private fun MemoriesHeader(title: String, onThisDay: String?, scroll: MjHeaderScroll) {
    if (onThisDay == null) {
        MjLargeHeader(title, null, scroll)
        return
    }
    Box(
        Modifier.graphicsLayer { translationY = -scroll.collapsedPx }.semantics {
            heading()
            text = AnnotatedString(onThisDay)
        },
    ) {
        MjLargeHeader(title, onThisDay, scroll, travels = false)
    }
}
