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
