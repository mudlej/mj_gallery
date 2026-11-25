package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

const val MJ_LARGE_HEADER_TAG = "mj-large-header"

private val HeaderTitleSize = 40.sp
private val HeaderTitleLine = 48.sp
private val HeaderSupportingLine = 20.sp
private val HeaderTop = 4.dp
private val HeaderGap = 2.dp
private val HeaderBottom = 14.dp

@Stable
class MjHeaderScroll internal constructor(val heightPx: Float) {
    private var source by mutableStateOf({ 0f })

    fun attach(source: () -> Float) {
        this.source = source
    }

    fun px(): Float = source().coerceIn(0f, heightPx)

    fun collapsed(): Float = px() / heightPx
}

@Composable
fun mjLargeHeaderHeight(): Dp = with(LocalDensity.current) {
    HeaderTop + HeaderTitleLine.toDp() + HeaderGap + HeaderSupportingLine.toDp() + HeaderBottom
}

@Composable
fun rememberMjHeaderScroll(): MjHeaderScroll {
    val heightPx = with(LocalDensity.current) { mjLargeHeaderHeight().toPx() }
    return remember(heightPx) { MjHeaderScroll(heightPx) }
}

fun LazyListState.mjScrolledPx(): Float {
    val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
    return if (first.index == 0) -first.offset.toFloat() else Float.MAX_VALUE
}

fun LazyGridState.mjScrolledPx(): Float {
    val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
    return if (first.index == 0) -first.offset.y.toFloat() else Float.MAX_VALUE
}

@Composable
fun MjLargeHeader(
    title: String,
    supporting: String?,
    scroll: MjHeaderScroll,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(mjLargeHeaderHeight())
            .graphicsLayer { translationY = -scroll.px() }
            .padding(start = 20.dp, end = 56.dp, top = HeaderTop, bottom = HeaderBottom)
            .testTag(MJ_LARGE_HEADER_TAG)
            .clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(HeaderGap, androidx.compose.ui.Alignment.Bottom),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmallEmphasized.copy(lineHeight = HeaderTitleLine),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = HeaderTitleSize, stepSize = 2.sp),
        )
        Text(
            text = supporting.orEmpty(),
            style = MaterialTheme.typography.labelLargeEmphasized.copy(lineHeight = HeaderSupportingLine),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
