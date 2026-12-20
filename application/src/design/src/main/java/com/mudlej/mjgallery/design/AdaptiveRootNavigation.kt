package com.mudlej.mjgallery.design

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class MjRootDestination(@StringRes val labelResource: Int) {
    TIMELINE(R.string.design_nav_timeline),
    ALBUMS(R.string.design_nav_albums),
    FOLDERS(R.string.design_nav_folders),
    MEMORIES(R.string.design_nav_memories),

    TRASH(R.string.design_nav_trash),
}
private val NavigationContainerShape = RoundedCornerShape(MjSizes.navigationContainerCornerRadius)
private val NavigationRowShape = RoundedCornerShape(percent = 50)
private val NavigationIndicatorShape = RoundedCornerShape(percent = 50)
private val IndicatorLeadSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 900f)
private val IndicatorTrailSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 340f)
private val PressSpring = spring<Float>(dampingRatio = 0.6f, stiffness = 1200f)
private val SelectSpring = spring<Float>(dampingRatio = 0.42f, stiffness = 520f)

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

internal fun RootIndicatorBounds.isNear(other: RootIndicatorBounds) =
    abs(left - other.left) < 2f && abs(top - other.top) < 2f && abs(right - other.right) < 2f && abs(bottom - other.bottom) < 2f

internal fun RootIndicatorBounds.lerp(other: RootIndicatorBounds, fraction: Float) = RootIndicatorBounds(
    left + (other.left - left) * fraction,
    top + (other.top - top) * fraction,
    right + (other.right - right) * fraction,
    bottom + (other.bottom - bottom) * fraction,
)

private class IndicatorEdges(start: RootIndicatorBounds) {
    private val left = Animatable(start.left)
    private val top = Animatable(start.top)
    private val right = Animatable(start.right)
    private val bottom = Animatable(start.bottom)
    val value get() = RootIndicatorBounds(left.value, top.value, right.value, bottom.value)

    suspend fun snapTo(target: RootIndicatorBounds) = coroutineScope {
        launch { left.snapTo(target.left) }
        launch { top.snapTo(target.top) }
        launch { right.snapTo(target.right) }
        launch { bottom.snapTo(target.bottom) }
    }

    suspend fun animateTo(target: RootIndicatorBounds) = coroutineScope {
        val forward = target.left + target.right > left.value + right.value
        launch { left.animateTo(target.left, if (forward) IndicatorTrailSpring else IndicatorLeadSpring) }
        launch { right.animateTo(target.right, if (forward) IndicatorLeadSpring else IndicatorTrailSpring) }
        launch { top.animateTo(target.top, IndicatorLeadSpring) }
        launch { bottom.animateTo(target.bottom, IndicatorLeadSpring) }
    }
}

internal fun resolveRootIndicatorTarget(
    selected: MjRootDestination,
    itemBounds: Map<MjRootDestination, RootIndicatorBounds>,
): RootIndicatorBounds? = itemBounds[selected]

internal data class StripKeyboardFocus(
    val focusedDestination: MjRootDestination?,
    val restoreSelected: Boolean,
)

internal fun nextStripKeyboardFocus(
    current: StripKeyboardFocus,
    destination: MjRootDestination,
    isFocused: Boolean,
    keyboard: Boolean,
): StripKeyboardFocus = when {
    isFocused -> StripKeyboardFocus(destination, keyboard)
    current.focusedDestination == destination -> StripKeyboardFocus(null, false)
    else -> current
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
    swipeProgress: () -> Float = { 0f },
    animated: Boolean = true,
) {
    val navigationDescription = stringResource(R.string.design_navigation_region)
    val inputModeManager = LocalInputModeManager.current
    val inputMode = inputModeManager.inputMode
    val restoreSelectedKeyboardFocus = rememberSaveable { mutableStateOf(false) }
    val focusedNavigationItem = remember { mutableStateOf<MjRootDestination?>(null) }
    val focusRequesters = remember {
        MjRootDestination.entries.associateWith { FocusRequester() }
    }
    val markKeyboardFocus = remember(inputModeManager, restoreSelectedKeyboardFocus) {
        { destination: MjRootDestination, isFocused: Boolean ->
            val next = nextStripKeyboardFocus(
                current = StripKeyboardFocus(focusedNavigationItem.value, restoreSelectedKeyboardFocus.value),
                destination = destination,
                isFocused = isFocused,
                keyboard = inputModeManager.inputMode == InputMode.Keyboard,
            )
            focusedNavigationItem.value = next.focusedDestination
            restoreSelectedKeyboardFocus.value = next.restoreSelected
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
    fun indicatorTargetFor(destination: MjRootDestination) = resolveRootIndicatorTarget(destination, indicatorItemBounds)
    val indicatorTarget = indicatorTargetFor(selected)
    val currentSelected by rememberUpdatedState(selected)
    val currentSwipe by rememberUpdatedState(swipeProgress)
    val highlighted by remember {
        derivedStateOf {
            val swipe = currentSwipe()
            MjRootDestination.entries.getOrNull(currentSelected.ordinal + if (swipe > 0f) 1 else -1)
                ?.takeIf { abs(swipe) >= 0.5f } ?: currentSelected
        }
    }

    val containerShape = if (decision.layout == MjNavigationLayout.BOTTOM_ROW) NavigationRowShape else NavigationContainerShape
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    Box(modifier = modifier, contentAlignment = AbsoluteAlignment.TopLeft) {
        Surface(
            modifier = Modifier
                .absoluteOffset(bounds.leftDp.dp, bounds.topDp.dp)
                .width(bounds.widthDp.dp)
                .height(bounds.heightDp.dp)
                .dropShadow(containerShape, Shadow(
                    radius = MjSizes.navigationShadowRadius,
                    color = Color.Black,
                    offset = DpOffset(0.dp, MjSizes.navigationShadowOffset),
                    alpha = if (light) 0.14f else 0.45f,
                ))
                .semantics {
                    isTraversalGroup = true
                    contentDescription = navigationDescription
                }
                .selectableGroup()
                .focusGroup(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = containerShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (light) 0.45f else 0.3f)),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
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
                val rows: @Composable (Boolean, RootIndicatorBounds?) -> Unit = { overlay, indicatorBounds ->
                    val cutout: (MjRootDestination) -> RootIndicatorBounds? = { destination ->
                        val item = indicatorItemBounds[destination]
                        if (indicatorBounds == null || item == null) null else RootIndicatorBounds(
                            indicatorBounds.left - item.left, indicatorBounds.top - item.top,
                            indicatorBounds.right - item.left, indicatorBounds.bottom - item.top,
                        )
                    }
                    val row: @Composable (List<MjRootDestination>, Modifier, Boolean) -> Unit = { destinations, rowModifier, byLabel ->
                        NavigationRow(
                            destinations = destinations,
                            selected = selected,
                            highlighted = highlighted,
                            onSelect = onSelect,
                            minimumHeightDp = decision.navigationItemHeightDp,
                            focusRequesters = focusRequesters,
                            onKeyboardFocus = markKeyboardFocus,
                            modifier = rowModifier,
                            weightItemsByLabel = byLabel,
                            onPositioned = if (overlay) { _, _ -> } else ::updateIndicatorBounds,
                            overlay = overlay,
                            cutout = cutout,
                        )
                    }
                    when (decision.layout) {
                        MjNavigationLayout.BOTTOM_REFLOW -> Column(
                            modifier = Modifier.padding(MjSizes.navigationVerticalPadding),
                            verticalArrangement = Arrangement.spacedBy(MjSizes.navigationItemGap),
                        ) {
                            row(MjRootDestination.entries.take(3), Modifier, true)
                            row(MjRootDestination.entries.drop(3), Modifier, true)
                        }
                        MjNavigationLayout.BOTTOM_ROW ->
                            row(MjRootDestination.entries, Modifier.padding(MjSizes.navigationVerticalPadding), false)
                    }
                }
                var overlayBounds: RootIndicatorBounds? = null
                if (indicatorTarget != null) {
                    val indicator = remember { IndicatorEdges(indicatorTarget) }
                    val shown = remember { arrayOf(indicatorTarget) }
                    val arrived = remember(indicatorTarget) { shown[0].isNear(indicatorTarget) }
                    LaunchedEffect(indicatorTarget) {
                        if (arrived || !animated) indicator.snapTo(indicatorTarget)
                        else indicator.animateTo(indicatorTarget)
                    }
                    val base = if (arrived || !animated) indicatorTarget else indicator.value
                    val progress = swipeProgress()
                    val neighbor = MjRootDestination.entries
                        .getOrNull(selected.ordinal + if (progress > 0f) 1 else -1)
                        ?.takeIf { progress != 0f }
                        ?.let(::indicatorTargetFor)
                    val animatedBounds = neighbor?.let { base.lerp(it, abs(progress).coerceAtMost(1f)) } ?: base
                    shown[0] = animatedBounds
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
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    overlayBounds = animatedBounds
                }
                rows(false, overlayBounds)
                overlayBounds?.let { inside ->
                    Box(Modifier.fillMaxSize().clearAndSetSemantics {}.indicatorClip(inside, ClipOp.Intersect)) { rows(true, null) }
                }
            }
        }
    }
}

@Composable
private fun NavigationRow(
    destinations: List<MjRootDestination>,
    selected: MjRootDestination,
    highlighted: MjRootDestination,
    onSelect: (MjRootDestination) -> Unit,
    minimumHeightDp: Float,
    focusRequesters: Map<MjRootDestination, FocusRequester>,
    onKeyboardFocus: (MjRootDestination, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    weightItemsByLabel: Boolean = false,
    onPositioned: (MjRootDestination, LayoutCoordinates) -> Unit,
    overlay: Boolean = false,
    cutout: (MjRootDestination) -> RootIndicatorBounds? = { null },
) {
    val labelStyle = navigationLabelStyle()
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
                highlighted = highlighted,
                traversalIndex = destination.ordinal,
                onSelect = onSelect,
                minimumHeightDp = minimumHeightDp,
                focusRequester = focusRequesters.getValue(destination),
                onKeyboardFocus = { isFocused -> onKeyboardFocus(destination, isFocused) },
                modifier = Modifier.weight(itemWeight),
                onPositioned = onPositioned,
                overlay = overlay,
                cutout = cutout(destination),
            )
        }
    }
}

@Composable
private fun RootNavigationItem(
    destination: MjRootDestination,
    label: String,
    selected: MjRootDestination,
    highlighted: MjRootDestination,
    traversalIndex: Int,
    onSelect: (MjRootDestination) -> Unit,
    minimumHeightDp: Float,
    focusRequester: FocusRequester,
    onKeyboardFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onPositioned: (MjRootDestination, LayoutCoordinates) -> Unit,
    overlay: Boolean = false,
    cutout: RootIndicatorBounds? = null,
) {
    val isSelected = destination == selected
    val active = destination == highlighted
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRingColor = if (active && focused) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.primary
    val focusModifier = if (focused && !overlay) {
        Modifier.border(MjSizes.focusStroke, focusRingColor, NavigationIndicatorShape)
    } else {
        Modifier
    }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.9f else 1f, PressSpring, label = "press")
    val iconScale by animateFloatAsState(if (active && overlay) 1.08f else 1f, SelectSpring, label = "select")
    val contentColor = if (overlay) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant
    val iconImage = if (active && overlay) destination.selectedIcon else destination.icon
    val labelWeight = if (active && overlay) FontWeight.SemiBold else FontWeight.Medium
    val baseModifier = modifier.heightIn(min = minimumHeightDp.dp)
    val fullModifier = if (overlay) {
        baseModifier.clearAndSetSemantics {}
    } else {
        baseModifier
            .onGloballyPositioned { onPositioned(destination, it) }
            .then(focusModifier)
            .focusRequester(focusRequester)
            .onFocusChanged { state -> onKeyboardFocus(state.isFocused) }
            .selectable(
                selected = isSelected,
                onClick = { onSelect(destination) },
                role = Role.Tab,
                interactionSource = interaction,
                indication = null,
            )
            .semantics(mergeDescendants = true) {
                this.traversalIndex = traversalIndex.toFloat()
            }
            .indicatorClip(cutout, ClipOp.Difference)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
    }
    Column(
        modifier = fullModifier
            .padding(horizontal = MjSpacing.xxs, vertical = MjSizes.navigationItemVerticalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MjSizes.navigationLabelGap, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = iconImage,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(MjSizes.navigationIcon).graphicsLayer {
                scaleX = iconScale
                scaleY = iconScale
            },
        )
        Text(
            text = label,
            style = navigationLabelStyle().copy(fontWeight = labelWeight),
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.wrapContentWidth(unbounded = true),
        )
    }
}

@Composable
private fun navigationLabelStyle() = navigationLabelStyle(MaterialTheme.typography)

internal fun navigationLabelStyle(typography: Typography) = typography.labelMedium.copy(
    fontFamily = MjDisplayFont,
    fontSize = 11.sp,
    lineHeight = 13.sp,
    fontWeight = FontWeight.Medium,
)

@Composable
fun measuredRootNavigationItemHeightDp(): Float {
    val labels = MjRootDestination.entries.map { stringResource(it.labelResource) }
    val style = navigationLabelStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, style, measurer, density) {
        val labelHeight = labels.maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.height } / density.density
        MjSizes.navigationItemVerticalPadding.value * 2f + MjSizes.navigationIcon.value + MjSizes.navigationLabelGap.value + labelHeight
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

private val MjRootDestination.selectedIcon: ImageVector
    get() = when (this) {
        MjRootDestination.TIMELINE -> Icons.Rounded.Schedule
        MjRootDestination.ALBUMS -> Icons.Rounded.PhotoLibrary
        MjRootDestination.FOLDERS -> Icons.Rounded.Folder
        MjRootDestination.MEMORIES -> Icons.Rounded.AutoAwesome
        MjRootDestination.TRASH -> Icons.Rounded.Delete
    }

private fun Modifier.indicatorClip(bounds: RootIndicatorBounds?, op: ClipOp): Modifier = if (bounds == null) this else drawWithContent {
    val path = Path().apply {
        addRoundRect(RoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom, CornerRadius(bounds.height / 2f)))
    }
    clipPath(path, op) { this@drawWithContent.drawContent() }
}
