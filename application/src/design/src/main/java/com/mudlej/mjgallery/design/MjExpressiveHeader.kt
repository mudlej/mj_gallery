package com.mudlej.mjgallery.design

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

const val MJ_LARGE_HEADER_TAG = "mj-large-header"

private val HeaderTitleSizes = listOf(34.sp, 30.sp, 26.sp, 22.sp)
private val HeaderTitleLine = 42.sp
private val HeaderSupportingLine = 20.sp
private val HeaderTop = 4.dp
private val HeaderGap = 2.dp
private val HeaderBottom = 14.dp

@Stable
class MjHeaderScroll internal constructor(private val titlePx: Float) : NestedScrollConnection {
    var heightPx by mutableFloatStateOf(titlePx)
        private set
    private var taken by mutableFloatStateOf(0f)
    private var bodyAtTop by mutableStateOf({ true })

    val collapsedPx: Float get() = if (bodyAtTop()) taken else heightPx

    fun collapsed(): Float = (collapsedPx / titlePx).coerceIn(0f, 1f)

    fun resize(heightPx: Float) {
        this.heightPx = heightPx.coerceAtLeast(titlePx)
        taken = taken.coerceIn(0f, this.heightPx)
    }

    internal fun bind(atTop: () -> Boolean) {
        bodyAtTop = atTop
    }

    internal fun unbind() {
        bodyAtTop = { true }
        taken = 0f
    }

    internal suspend fun settle(atTop: Boolean, scrollable: Boolean) {
        if (!atTop) taken = heightPx
        else if (taken >= heightPx && scrollable) animate(heightPx, 0f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { value, _ ->
            taken = value
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0f || !bodyAtTop() || taken >= heightPx) return Offset.Zero
        val used = available.y.coerceAtLeast(taken - heightPx)
        taken -= used
        return Offset(0f, used)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0f || taken <= 0f) return Offset.Zero
        if (taken > heightPx) taken = heightPx
        val used = available.y.coerceAtMost(taken)
        taken -= used
        return Offset(0f, used)
    }
}

@Composable
fun mjLargeHeaderHeight(): Dp = with(LocalDensity.current) {
    HeaderTop + HeaderTitleLine.toDp() + HeaderGap + HeaderSupportingLine.toDp() + HeaderBottom
}

@Composable
fun rememberMjHeaderScroll(): MjHeaderScroll {
    val titlePx = with(LocalDensity.current) { mjLargeHeaderHeight().toPx() }
    return remember(titlePx) { MjHeaderScroll(titlePx) }
}

fun Modifier.mjUnderHeader(scroll: MjHeaderScroll?): Modifier = if (scroll == null) this else this
    .nestedScroll(scroll)
    .offset { IntOffset(0, (scroll.heightPx - scroll.collapsedPx).roundToInt()) }

@Composable
fun MjHeaderSettle(scroll: MjHeaderScroll?, state: LazyListState) {
    HeaderSettle(scroll, state, { state.isScrollInProgress }, { state.canScrollForward }) {
        state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
    }
}

@Composable
fun MjHeaderSettle(scroll: MjHeaderScroll?, state: LazyGridState) {
    HeaderSettle(scroll, state, { state.isScrollInProgress }, { state.canScrollForward }) {
        state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
    }
}

@Composable
private fun HeaderSettle(scroll: MjHeaderScroll?, body: Any, busy: () -> Boolean, scrollable: () -> Boolean, atTop: () -> Boolean) {
    if (scroll == null) return
    DisposableEffect(scroll, body) {
        scroll.bind(atTop)
        onDispose { scroll.unbind() }
    }
    LaunchedEffect(scroll, body) {
        snapshotFlow { if (busy()) null else atTop() }.collectLatest { top -> if (top != null) scroll.settle(top, scrollable()) }
    }
}

@Composable
fun MjLargeHeader(
    title: String,
    supporting: String?,
    scroll: MjHeaderScroll,
    modifier: Modifier = Modifier,
    travels: Boolean = true,
    supportingIsHeading: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(mjLargeHeaderHeight())
            .then(if (travels) Modifier.graphicsLayer { translationY = -scroll.collapsedPx } else Modifier)
            .testTag(MJ_LARGE_HEADER_TAG)
            .padding(start = 20.dp, end = 56.dp, top = HeaderTop, bottom = HeaderBottom),
        verticalArrangement = Arrangement.spacedBy(HeaderGap, Alignment.Bottom),
    ) {
        var step by remember(title) { mutableIntStateOf(0) }
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmallEmphasized.copy(
                fontSize = HeaderTitleSizes[step],
                lineHeight = HeaderTitleLine,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (it.hasVisualOverflow && step < HeaderTitleSizes.lastIndex) step++ },
            modifier = Modifier.clearAndSetSemantics {},
        )
        Text(
            text = supporting.orEmpty(),
            style = MaterialTheme.typography.labelLarge.copy(lineHeight = HeaderSupportingLine),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = when {
                supporting.isNullOrEmpty() -> Modifier.clearAndSetSemantics {}
                supportingIsHeading -> Modifier.semantics { heading() }
                else -> Modifier
            },
        )
    }
}
