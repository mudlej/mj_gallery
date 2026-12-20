package com.mudlej.mjgallery.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.ZoomableState

internal enum class ZoomPanDirection { LEFT, RIGHT, UP, DOWN }

internal data class ZoomActionLabels(
    val zoomIn: String,
    val zoomOut: String,
    val reset: String,
    val panLeft: String,
    val panRight: String,
    val panUp: String,
    val panDown: String,
)

@Composable
internal fun zoomActionLabels(): ZoomActionLabels = ZoomActionLabels(
    zoomIn = stringResource(R.string.media_zoom_in),
    zoomOut = stringResource(R.string.media_zoom_out),
    reset = stringResource(R.string.media_zoom_reset),
    panLeft = stringResource(R.string.media_pan_left),
    panRight = stringResource(R.string.media_pan_right),
    panUp = stringResource(R.string.media_pan_up),
    panDown = stringResource(R.string.media_pan_down),
)

private const val ZOOM_EPSILON = 0.001f
private const val PAN_EPSILON = 0.5f
private const val PAN_FRACTION = 0.5f

internal fun zoomCanZoomIn(userZoom: Float): Boolean = userZoom < MAXIMUM_ZOOM - ZOOM_EPSILON

internal fun zoomCanZoomOut(userZoom: Float): Boolean = userZoom > 1f + ZOOM_EPSILON

internal fun zoomContentBounds(
    contentWidth: Float,
    contentHeight: Float,
    scaleX: Float,
    scaleY: Float,
    offsetX: Float,
    offsetY: Float,
    originX: Float = 0f,
    originY: Float = 0f,
): Rect? {
    if (contentWidth <= 0f || contentHeight <= 0f || scaleX <= 0f || scaleY <= 0f) return null
    val left = offsetX + contentWidth * originX * (1f - scaleX)
    val top = offsetY + contentHeight * originY * (1f - scaleY)
    return Rect(left, top, left + contentWidth * scaleX, top + contentHeight * scaleY)
}

internal fun zoomPanDirections(bounds: Rect, viewport: IntSize): List<ZoomPanDirection> {
    if (viewport.width <= 0 || viewport.height <= 0) return emptyList()
    val directions = ArrayList<ZoomPanDirection>(4)
    if (bounds.left < -PAN_EPSILON) directions += ZoomPanDirection.LEFT
    if (bounds.right > viewport.width + PAN_EPSILON) directions += ZoomPanDirection.RIGHT
    if (bounds.top < -PAN_EPSILON) directions += ZoomPanDirection.UP
    if (bounds.bottom > viewport.height + PAN_EPSILON) directions += ZoomPanDirection.DOWN
    return directions
}

internal fun zoomPanOffset(direction: ZoomPanDirection, viewport: IntSize): Offset = when (direction) {
    ZoomPanDirection.LEFT -> Offset(viewport.width * PAN_FRACTION, 0f)
    ZoomPanDirection.RIGHT -> Offset(-viewport.width * PAN_FRACTION, 0f)
    ZoomPanDirection.UP -> Offset(0f, viewport.height * PAN_FRACTION)
    ZoomPanDirection.DOWN -> Offset(0f, -viewport.height * PAN_FRACTION)
}

enum class ViewerZoomCommand { ZOOM_IN, ZOOM_OUT, RESET }

class ViewerZoomControl {
    var fitted by mutableStateOf(false)
        private set
    private var owner: Any? = null
    private var handler: ((ViewerZoomCommand) -> Unit)? = null

    fun dispatch(command: ViewerZoomCommand) { handler?.invoke(command) }

    internal fun attach(owner: Any, handler: (ViewerZoomCommand) -> Unit) {
        this.owner = owner
        this.handler = handler
    }

    internal fun fitted(owner: Any, value: Boolean) {
        if (this.owner === owner) fitted = value
    }

    internal fun detach(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            this.handler = null
            fitted = false
        }
    }
}

val LocalViewerZoomControl = staticCompositionLocalOf { ViewerZoomControl() }

@Composable
internal fun rememberViewerZoomControl(zoom: ZoomableState, scope: CoroutineScope) {
    val control = LocalViewerZoomControl.current
    DisposableEffect(control, zoom, scope) {
        control.attach(zoom) { command ->
            scope.launch {
                val userZoom = zoom.contentTransformation.scaleMetadata.userZoom
                when (command) {
                    ViewerZoomCommand.ZOOM_IN -> if (zoomCanZoomIn(userZoom)) zoom.zoomBy(2f)
                    ViewerZoomCommand.ZOOM_OUT -> if (zoomCanZoomOut(userZoom)) zoom.zoomBy(0.5f)
                    ViewerZoomCommand.RESET -> if (zoomCanZoomOut(userZoom)) zoom.resetZoom()
                }
            }
        }
        onDispose { control.detach(zoom) }
    }
    LaunchedEffect(control, zoom) {
        snapshotFlow { (zoom.zoomFraction ?: 0f) <= 0.001f }.collect { control.fitted(zoom, it) }
    }
}

internal fun zoomAccessibilityActions(
    zoom: ZoomableState,
    scope: CoroutineScope,
    viewport: IntSize,
    labels: ZoomActionLabels,
): List<CustomAccessibilityAction> {
    val transformation = zoom.contentTransformation
    val userZoom = transformation.scaleMetadata.userZoom
    val actions = ArrayList<CustomAccessibilityAction>(7)
    if (zoomCanZoomIn(userZoom)) {
        actions += CustomAccessibilityAction(labels.zoomIn) { scope.launch { zoom.zoomBy(2f) }; true }
    }
    if (zoomCanZoomOut(userZoom)) {
        actions += CustomAccessibilityAction(labels.zoomOut) { scope.launch { zoom.zoomBy(0.5f) }; true }
        actions += CustomAccessibilityAction(labels.reset) { scope.launch { zoom.resetZoom() }; true }
    }
    if (transformation.isSpecified) {
        val origin = transformation.transformOrigin
        val bounds = zoomContentBounds(
            contentWidth = transformation.contentSize.width,
            contentHeight = transformation.contentSize.height,
            scaleX = transformation.scale.scaleX,
            scaleY = transformation.scale.scaleY,
            offsetX = transformation.offset.x,
            offsetY = transformation.offset.y,
            originX = origin.pivotFractionX,
            originY = origin.pivotFractionY,
        )
        if (bounds != null) {
            zoomPanDirections(bounds, viewport).forEach { direction ->
                val label = when (direction) {
                    ZoomPanDirection.LEFT -> labels.panLeft
                    ZoomPanDirection.RIGHT -> labels.panRight
                    ZoomPanDirection.UP -> labels.panUp
                    ZoomPanDirection.DOWN -> labels.panDown
                }
                val offset = zoomPanOffset(direction, viewport)
                actions += CustomAccessibilityAction(label) { scope.launch { zoom.panBy(offset) }; true }
            }
        }
    }
    return actions
}
