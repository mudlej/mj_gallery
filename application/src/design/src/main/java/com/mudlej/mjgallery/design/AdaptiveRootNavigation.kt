package com.mudlej.mjgallery.design

import androidx.annotation.StringRes
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.animateValueAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class MjRootDestination(@StringRes val labelResource: Int) {
    TIMELINE(R.string.design_nav_timeline),
    ALBUMS(R.string.design_nav_albums),
    FOLDERS(R.string.design_nav_folders),
    MEMORIES(R.string.design_nav_memories),

    TRASH(R.string.design_nav_trash),
}
enum class MjWindowWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

fun resolveMjWindowWidthClass(widthDp: Float): MjWindowWidthClass {
    require(widthDp > 0f)
    return when {
        widthDp < 600f -> MjWindowWidthClass.COMPACT
        widthDp < 840f -> MjWindowWidthClass.MEDIUM
        else -> MjWindowWidthClass.EXPANDED
    }
}

enum class MjNavigationLayout { BOTTOM_ROW, BOTTOM_REFLOW }

private val NavigationContainerShape = RoundedCornerShape(MjSizes.navigationContainerCornerRadius)
private val NavigationIndicatorShape = RoundedCornerShape(MjSizes.navigationIndicatorCornerRadius)
private const val NavigationIndicatorDurationMillis = 260
private val NavigationIndicatorEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

@Immutable
internal data class RootIndicatorBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

internal val RootIndicatorBoundsVectorConverter = TwoWayConverter<RootIndicatorBounds, AnimationVector4D>(
    convertToVector = { bounds ->
        AnimationVector4D(bounds.left, bounds.top, bounds.right, bounds.bottom)
    },
    convertFromVector = { vector ->
        RootIndicatorBounds(vector.v1, vector.v2, vector.v3, vector.v4)
    },
)

internal fun resolveRootIndicatorTarget(
    selected: MjRootDestination,
    itemBounds: Map<MjRootDestination, RootIndicatorBounds>,
): RootIndicatorBounds? = itemBounds[selected]

internal fun resolveSingleRowIndicatorTarget(
    selected: MjRootDestination,
    layoutDirection: LayoutDirection,
    width: Float,
    height: Float,
    horizontalPadding: Float,
    verticalPadding: Float,
    itemGap: Float,
): RootIndicatorBounds {
    val count = MjRootDestination.entries.size
    val itemWidth = (width - horizontalPadding * 2f - itemGap * (count - 1)).coerceAtLeast(0f) / count
    val logicalIndex = selected.ordinal
    val physicalIndex = if (layoutDirection == LayoutDirection.Ltr) logicalIndex else count - logicalIndex - 1
    val left = horizontalPadding + physicalIndex * (itemWidth + itemGap)
    return RootIndicatorBounds(
        left = left,
        top = verticalPadding,
        right = left + itemWidth,
        bottom = (height - verticalPadding).coerceAtLeast(verticalPadding),
    )
}

private fun LayoutCoordinates.rootIndicatorBoundsOf(child: LayoutCoordinates): RootIndicatorBounds? {
    if (!isAttached || !child.isAttached) return null
    val host = boundsInWindow()
    val item = child.boundsInWindow()
    if (item.width <= 0f || item.height <= 0f) return null
    return RootIndicatorBounds(
        left = item.left - host.left,
        top = item.top - host.top,
        right = item.right - host.left,
        bottom = item.bottom - host.top,
    )
}

@Immutable
data class MjLayoutBounds(
    val leftDp: Float,
    val topDp: Float,
    val rightDp: Float,
    val bottomDp: Float,
) {
    init {
        require(leftDp >= 0f && topDp >= 0f)
        require(rightDp >= leftDp && bottomDp >= topDp)
    }

    val widthDp: Float get() = rightDp - leftDp
    val heightDp: Float get() = bottomDp - topDp
}

@Immutable
data class MjRootLayoutRegion(
    val bounds: MjLayoutBounds,
    val bottomOverlayClearanceDp: Float,
) {
    init {
        require(bottomOverlayClearanceDp >= 0f)
    }
}

@Immutable
data class MjNavigationDecision(
    val windowWidthClass: MjWindowWidthClass,
    val layout: MjNavigationLayout,
    val safeBounds: MjLayoutBounds,
    val paneBounds: MjLayoutBounds,
    val navigationBounds: MjLayoutBounds,
    val contentBounds: MjLayoutBounds,
    val contentRegions: List<MjRootLayoutRegion>,
    val navigationItemHeightDp: Float,
)

fun resolveMjNavigationLayout(
    widthDp: Float,
    heightDp: Float,
    fontScale: Float,
    layoutDirection: LayoutDirection,
    safeInsets: MjSafeInsets,
    hinge: MjSeparatingHinge?,
): MjNavigationDecision {
    require(widthDp > 0f && heightDp > 0f && fontScale > 0f)
    val safeLeft = if (layoutDirection == LayoutDirection.Ltr) safeInsets.startDp else safeInsets.endDp
    val safeRight = widthDp - if (layoutDirection == LayoutDirection.Ltr) safeInsets.endDp else safeInsets.startDp
    val safeBounds = MjLayoutBounds(
        leftDp = safeLeft.coerceAtMost(widthDp),
        topDp = safeInsets.topDp.coerceAtMost(heightDp),
        rightDp = safeRight.coerceIn(safeLeft.coerceAtMost(widthDp), widthDp),
        bottomDp = (heightDp - safeInsets.bottomDp).coerceIn(safeInsets.topDp.coerceAtMost(heightDp), heightDp),
    )
    val hingeSafeRegions = splitHingeSafeRegions(safeBounds, hinge, layoutDirection)
    val pane = selectNavigationPane(hingeSafeRegions, hinge)
    val itemHeight = maxOf(
        MjSizes.preferredTouchTarget.value,
        MjSizes.icon.value +
            MjSizes.navigationLabelLineHeight.value * fontScale +
            MjSpacing.xs.value,
    )
    val margin = MjSizes.navigationOuterMargin.value
    val horizontalMargin = MjSizes.navigationHorizontalMargin.value
    val maximumNavigationWidth = MjSizes.navigationMaximumWidth.value
    val availableNavigationWidth = (pane.widthDp - horizontalMargin * 2f).coerceAtLeast(0f)
    val navigationWidth = minOf(availableNavigationWidth, maximumNavigationWidth)
    val navigationLeft = pane.leftDp + (pane.widthDp - navigationWidth) / 2f
    val destinationCount = MjRootDestination.entries.size
    val oneRowItemWidth = (
        navigationWidth -
            MjSpacing.xs.value * 2f -
            MjSizes.navigationItemGap.value * (destinationCount - 1)
        ).coerceAtLeast(0f) / destinationCount
    val oneRowLabelsFit = oneRowItemWidth >= MjSizes.navigationLabelMinimumWidth.value * fontScale
    val layout = if (fontScale >= 1.8f || pane.widthDp < 360f || !oneRowLabelsFit) {
        MjNavigationLayout.BOTTOM_REFLOW
    } else {
        MjNavigationLayout.BOTTOM_ROW
    }
    val rowCount = if (layout == MjNavigationLayout.BOTTOM_REFLOW) 2 else 1
    val navigationHeight =
        itemHeight * rowCount +
            MjSizes.navigationItemGap.value * (rowCount - 1) +
            MjSizes.navigationVerticalPadding.value * 2f
    val navigationTop = (pane.bottomDp - margin - navigationHeight).coerceAtLeast(pane.topDp)
    val navigation = MjLayoutBounds(
        leftDp = navigationLeft,
        topDp = navigationTop,
        rightDp = navigationLeft + navigationWidth,
        bottomDp = (navigationTop + navigationHeight).coerceAtMost(pane.bottomDp),
    )
    val content = MjLayoutBounds(
        leftDp = pane.leftDp,
        topDp = pane.topDp,
        rightDp = pane.rightDp,
        bottomDp = (navigation.topDp - margin).coerceAtLeast(pane.topDp),
    )
    val contentRegions = hingeSafeRegions.map { region ->
        MjRootLayoutRegion(
            bounds = region,
            bottomOverlayClearanceDp = if (region == pane) {
                region.bottomDp - navigation.topDp + MjSpacing.sm.value
            } else {
                0f
            },
        )
    }
    return MjNavigationDecision(
        windowWidthClass = resolveMjWindowWidthClass(widthDp),
        layout = layout,
        safeBounds = safeBounds,
        paneBounds = pane,
        navigationBounds = navigation,
        contentBounds = content,
        contentRegions = contentRegions,
        navigationItemHeightDp = itemHeight,
    )
}

private fun splitHingeSafeRegions(
    safeBounds: MjLayoutBounds,
    hinge: MjSeparatingHinge?,
    layoutDirection: LayoutDirection,
): List<MjLayoutBounds> {
    if (hinge == null) return listOf(safeBounds)
    return when (hinge.orientation) {
        MjHingeOrientation.VERTICAL -> {
            if (hinge.endDp <= safeBounds.leftDp || hinge.startDp >= safeBounds.rightDp) {
                return listOf(safeBounds)
            }
            val left = MjLayoutBounds(
                safeBounds.leftDp,
                safeBounds.topDp,
                hinge.startDp.coerceIn(safeBounds.leftDp, safeBounds.rightDp),
                safeBounds.bottomDp,
            )
            val right = MjLayoutBounds(
                hinge.endDp.coerceIn(safeBounds.leftDp, safeBounds.rightDp),
                safeBounds.topDp,
                safeBounds.rightDp,
                safeBounds.bottomDp,
            )
            if (layoutDirection == LayoutDirection.Ltr) listOf(left, right) else listOf(right, left)
        }
        MjHingeOrientation.HORIZONTAL -> {
            if (hinge.endDp <= safeBounds.topDp || hinge.startDp >= safeBounds.bottomDp) {
                return listOf(safeBounds)
            }
            listOf(
                MjLayoutBounds(
                    safeBounds.leftDp,
                    safeBounds.topDp,
                    safeBounds.rightDp,
                    hinge.startDp.coerceIn(safeBounds.topDp, safeBounds.bottomDp),
                ),
                MjLayoutBounds(
                    safeBounds.leftDp,
                    hinge.endDp.coerceIn(safeBounds.topDp, safeBounds.bottomDp),
                    safeBounds.rightDp,
                    safeBounds.bottomDp,
                ),
            )
        }
    }
}

private fun selectNavigationPane(
    regions: List<MjLayoutBounds>,
    hinge: MjSeparatingHinge?,
): MjLayoutBounds {
    if (regions.size == 1) return regions.single()
    if (hinge?.orientation == MjHingeOrientation.HORIZONTAL) return regions.last()
    val first = regions.first()
    val second = regions.last()
    return if (first.widthDp >= second.widthDp) first else second
}

@Composable
fun AdaptiveRootNavigation(
    selected: MjRootDestination,
    onSelect: (MjRootDestination) -> Unit,
    decision: MjNavigationDecision,
    modifier: Modifier = Modifier,
) {
    val navigationDescription = stringResource(R.string.design_navigation_region)
    val inputModeManager = LocalInputModeManager.current
    val inputMode = inputModeManager.inputMode
    val restoreSelectedKeyboardFocus = rememberSaveable { mutableStateOf(false) }
    val focusRequesters = remember {
        MjRootDestination.entries.associateWith { FocusRequester() }
    }
    val markKeyboardFocus = remember(inputModeManager, restoreSelectedKeyboardFocus) {
        {
            if (inputModeManager.inputMode == InputMode.Keyboard) {
                restoreSelectedKeyboardFocus.value = true
            }
        }
    }
    LaunchedEffect(selected, inputMode, restoreSelectedKeyboardFocus.value) {
        if (restoreSelectedKeyboardFocus.value && inputMode == InputMode.Keyboard) {
            focusRequesters.getValue(selected).requestFocus()
        }
    }

    val indicatorItemBounds = remember { mutableStateMapOf<MjRootDestination, RootIndicatorBounds>() }
    val itemCoordinates = remember { mutableMapOf<MjRootDestination, LayoutCoordinates>() }
    var indicatorHostCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun updateIndicatorBounds(destination: MjRootDestination, coordinates: LayoutCoordinates) {
        itemCoordinates[destination] = coordinates
        indicatorHostCoordinates
            ?.rootIndicatorBoundsOf(coordinates)
            ?.let { indicatorItemBounds[destination] = it }
    }

    val bounds = decision.navigationBounds
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val indicatorTarget = when (decision.layout) {
        MjNavigationLayout.BOTTOM_ROW -> resolveSingleRowIndicatorTarget(
            selected = selected,
            layoutDirection = layoutDirection,
            width = with(density) { bounds.widthDp.dp.toPx() },
            height = with(density) { bounds.heightDp.dp.toPx() },
            horizontalPadding = with(density) { MjSpacing.xs.toPx() },
            verticalPadding = with(density) { MjSizes.navigationIndicatorVerticalPadding.toPx() },
            itemGap = with(density) { MjSizes.navigationItemGap.toPx() },
        )
        MjNavigationLayout.BOTTOM_REFLOW -> resolveRootIndicatorTarget(selected, indicatorItemBounds)
    }

    Box(modifier = modifier, contentAlignment = AbsoluteAlignment.TopLeft) {
        Surface(
            modifier = Modifier
                .absoluteOffset(bounds.leftDp.dp, bounds.topDp.dp)
                .width(bounds.widthDp.dp)
                .height(bounds.heightDp.dp)
                .semantics {
                    isTraversalGroup = true
                    contentDescription = navigationDescription
                }
                .selectableGroup()
                .focusGroup(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = NavigationContainerShape,
            tonalElevation = 0.dp,
            shadowElevation = MjSizes.navigationShadowElevation,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        indicatorHostCoordinates = coordinates
                        itemCoordinates.forEach { (destination, itemCoordinates) ->
                            coordinates.rootIndicatorBoundsOf(itemCoordinates)?.let {
                                indicatorItemBounds[destination] = it
                            }
                        }
                    },
                contentAlignment = AbsoluteAlignment.TopLeft,
            ) {
                if (indicatorTarget != null) {
                    val animatedBounds by animateValueAsState(
                        targetValue = indicatorTarget,
                        typeConverter = RootIndicatorBoundsVectorConverter,
                        animationSpec = tween(
                            durationMillis = NavigationIndicatorDurationMillis,
                            easing = NavigationIndicatorEasing,
                        ),
                        label = "root destination indicator",
                    )
                    Box(
                        modifier = Modifier
                            .absoluteOffset {
                                androidx.compose.ui.unit.IntOffset(
                                    animatedBounds.left.roundToInt(),
                                    animatedBounds.top.roundToInt(),
                                )
                            }
                            .size(
                                width = with(density) { animatedBounds.width.toDp() },
                                height = with(density) { animatedBounds.height.toDp() },
                            )
                            .clip(NavigationIndicatorShape)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                    )
                }
                when (decision.layout) {
                    MjNavigationLayout.BOTTOM_REFLOW -> Column(
                        modifier = Modifier.padding(
                            horizontal = MjSpacing.xxs,
                            vertical = MjSizes.navigationVerticalPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(MjSizes.navigationItemGap),
                    ) {
                        NavigationRow(
                            destinations = MjRootDestination.entries.take(3),
                            selected = selected,
                            onSelect = onSelect,
                            minimumHeightDp = decision.navigationItemHeightDp,
                            focusRequesters = focusRequesters,
                            onKeyboardFocus = markKeyboardFocus,
                            onPositioned = ::updateIndicatorBounds,
                            weightItemsByLabel = true,
                        )
                        NavigationRow(
                            destinations = MjRootDestination.entries.drop(3),
                            selected = selected,
                            onSelect = onSelect,
                            minimumHeightDp = decision.navigationItemHeightDp,
                            focusRequesters = focusRequesters,
                            onKeyboardFocus = markKeyboardFocus,
                            onPositioned = ::updateIndicatorBounds,
                            weightItemsByLabel = true,
                        )
                    }
                    MjNavigationLayout.BOTTOM_ROW -> NavigationRow(
                        destinations = MjRootDestination.entries,
                        selected = selected,
                        onSelect = onSelect,
                        minimumHeightDp = decision.navigationItemHeightDp,
                        focusRequesters = focusRequesters,
                        onKeyboardFocus = markKeyboardFocus,
                        onPositioned = ::updateIndicatorBounds,
                        modifier = Modifier.padding(
                            horizontal = MjSpacing.xs,
                            vertical = MjSizes.navigationVerticalPadding,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun NavigationRow(
    destinations: List<MjRootDestination>,
    selected: MjRootDestination,
    onSelect: (MjRootDestination) -> Unit,
    minimumHeightDp: Float,
    focusRequesters: Map<MjRootDestination, FocusRequester>,
    onKeyboardFocus: () -> Unit,
    modifier: Modifier = Modifier,
    weightItemsByLabel: Boolean = false,
    onPositioned: (MjRootDestination, LayoutCoordinates) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimumTouchTargetPixels = with(density) { MjSizes.minimumTouchTarget.toPx() }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MjSizes.navigationItemGap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        destinations.forEach { destination ->
            val label = stringResource(destination.labelResource)
            val itemWeight = if (weightItemsByLabel) {
                remember(label, labelStyle, textMeasurer, minimumTouchTargetPixels) {
                    maxOf(
                        textMeasurer.measure(
                            text = label,
                            style = labelStyle,
                            maxLines = 1,
                            softWrap = false,
                        ).size.width.toFloat(),
                        minimumTouchTargetPixels,
                    )
                }
            } else {
                1f
            }
            RootNavigationItem(
                destination = destination,
                label = label,
                selected = selected,
                traversalIndex = destination.ordinal,
                onSelect = onSelect,
                minimumHeightDp = minimumHeightDp,
                focusRequester = focusRequesters.getValue(destination),
                onKeyboardFocus = onKeyboardFocus,
                modifier = Modifier.weight(itemWeight),
                onPositioned = onPositioned,
            )
        }
    }
}

@Composable
private fun RootNavigationItem(
    destination: MjRootDestination,
    label: String,
    selected: MjRootDestination,
    traversalIndex: Int,
    onSelect: (MjRootDestination) -> Unit,
    minimumHeightDp: Float,
    focusRequester: FocusRequester,
    onKeyboardFocus: () -> Unit,
    modifier: Modifier = Modifier,
    onPositioned: (MjRootDestination, LayoutCoordinates) -> Unit,
) {
    val isSelected = destination == selected
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusModifier = if (focused) {
        Modifier.border(MjSizes.focusStroke, MaterialTheme.colorScheme.primary, NavigationIndicatorShape)
    } else {
        Modifier
    }
    val contentColor = if (isSelected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .heightIn(min = minimumHeightDp.dp)
            .then(focusModifier)
            .focusRequester(focusRequester)
            .onGloballyPositioned { onPositioned(destination, it) }
            .onFocusChanged { state ->
                if (state.isFocused) onKeyboardFocus()
            }
            .selectable(
                selected = isSelected,
                onClick = { if (!isSelected) onSelect(destination) },
                role = Role.Tab,
                interactionSource = interaction,
                indication = null,
            )
            .semantics(mergeDescendants = true) {
                this.traversalIndex = traversalIndex.toFloat()
            }
            .padding(horizontal = MjSpacing.xs, vertical = MjSpacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = destination.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(MjSizes.icon),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.wrapContentWidth(unbounded = true),
        )
    }
}

private val MjRootDestination.icon: ImageVector
    get() = when (this) {
        MjRootDestination.TIMELINE -> Icons.Outlined.Schedule
        MjRootDestination.ALBUMS -> Icons.Outlined.PhotoLibrary
        MjRootDestination.FOLDERS -> Icons.Outlined.Folder
        MjRootDestination.MEMORIES -> Icons.Outlined.AutoAwesome
        MjRootDestination.TRASH -> Icons.Outlined.DeleteOutline
    }
