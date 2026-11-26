package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.PixelSize
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
internal data class PreviewZoom(val factor: Float = 1f, val x: Float = Float.NaN, val y: Float = Float.NaN) {
    val zoomed: Boolean get() = factor > 1.001f

    fun stepped(up: Boolean, largest: Float): PreviewZoom {
        val next = (if (up) factor * 2 else factor / 2).coerceIn(1f, max(1f, largest))
        return if (next <= 1.001f) FIT else copy(factor = next)
    }

    companion object {
        val FIT = PreviewZoom()
        val Saver = Saver<PreviewZoom, FloatArray>({ floatArrayOf(it.factor, it.x, it.y) }, { PreviewZoom(it[0], it[1], it[2]) })

        const val MAX_SCALE = 4f
    }
}

internal data class ZoomView(val zoom: PreviewZoom, val source: PixelSize, val orientation: EditOrientation)

@Stable
internal class ZoomHold(val state: MutableState<PreviewZoom>) {
    var scale by mutableFloatStateOf(1f)
    var largest by mutableFloatStateOf(1f)
}

internal val LocalZoomHold = staticCompositionLocalOf<ZoomHold?> { null }

internal val LocalZoomView = staticCompositionLocalOf<ZoomView?> { null }

internal fun largestZoom(fit: PreviewFit): Float = max(1f, PreviewZoom.MAX_SCALE / fit.scale)

internal fun zoomedFit(fit: PreviewFit, region: EditCrop, view: Rect, zoom: ZoomView?): PreviewFit {
    if (zoom == null || !zoom.zoom.zoomed) return fit
    val scale = fit.scale * zoom.zoom.factor.coerceAtMost(largestZoom(fit))
    val centre = centre(zoom, region)
    val x = clampAxis(centre.x, region.left.toFloat(), region.right.toFloat(), view.width / (2 * scale))
    val y = clampAxis(centre.y, region.top.toFloat(), region.bottom.toFloat(), view.height / (2 * scale))
    return PreviewFit(scale, view.center.x - x * scale, view.center.y - y * scale)
}

private fun centre(zoom: ZoomView, region: EditCrop): Offset =
    if (zoom.zoom.x.isNaN() || zoom.zoom.y.isNaN()) Offset((region.left + region.right) / 2f, (region.top + region.bottom) / 2f)
    else displayPoint(zoom.zoom.x, zoom.zoom.y, zoom.source, zoom.orientation)

private fun clampAxis(centre: Float, start: Float, end: Float, half: Float): Float =
    if (end - start <= 2 * half) (start + end) / 2 else centre.coerceIn(start + half, end - half)

internal fun ZoomView.transformed(fit: PreviewFit, current: PreviewFit, region: EditCrop, view: Rect, centroid: Offset, pan: Offset,
    change: Float): PreviewZoom {
    val factor = (zoom.factor * change).coerceIn(1f, largestZoom(fit))
    if (factor <= 1.001f) return PreviewZoom.FIT
    val scale = fit.scale * factor
    val under = Offset((centroid.x - current.originX) / current.scale, (centroid.y - current.originY) / current.scale)
    val x = clampAxis((view.center.x - (centroid.x + pan.x - under.x * scale)) / scale, region.left.toFloat(), region.right.toFloat(),
        view.width / (2 * scale))
    val y = clampAxis((view.center.y - (centroid.y + pan.y - under.y * scale)) / scale, region.top.toFloat(), region.bottom.toFloat(),
        view.height / (2 * scale))
    val point = sourcePoint(x, y, source, orientation)
    return PreviewZoom(factor, point.x, point.y)
}

internal fun displayPoint(x: Float, y: Float, source: PixelSize, orientation: EditOrientation): Offset {
    val w = source.width.toFloat()
    val h = source.height.toFloat()
    val mx = if (orientation.mirrored) w - x else x
    return when (orientation.quarterTurns) {
        0 -> Offset(mx, y)
        1 -> Offset(h - y, mx)
        2 -> Offset(w - mx, h - y)
        else -> Offset(y, w - mx)
    }
}

internal fun sourcePoint(x: Float, y: Float, source: PixelSize, orientation: EditOrientation): Offset {
    val w = source.width.toFloat()
    val h = source.height.toFloat()
    val (sx, sy) = when (orientation.quarterTurns) {
        0 -> x to y
        1 -> y to h - x
        2 -> w - x to h - y
        else -> w - y to x
    }
    return Offset(if (orientation.mirrored) w - sx else sx, sy)
}

internal fun visibleArea(fit: PreviewFit, view: Rect, region: EditCrop, source: PixelSize, orientation: EditOrientation,
    previewScale: Float): EditorAreaRequest? {
    if (fit.scale <= previewScale * SHARP_ENOUGH) return null
    val left = max(region.left.toFloat(), (view.left - fit.originX) / fit.scale)
    val top = max(region.top.toFloat(), (view.top - fit.originY) / fit.scale)
    val right = min(region.right.toFloat(), (view.right - fit.originX) / fit.scale)
    val bottom = min(region.bottom.toFloat(), (view.bottom - fit.originY) / fit.scale)
    if (right <= left || bottom <= top) return null
    val marginX = (right - left) * AREA_MARGIN
    val marginY = (bottom - top) * AREA_MARGIN
    val display = EditGeometry.displaySize(source.width, source.height, orientation)
    val shown = EditCrop(max(0, floor(left - marginX).toInt()), max(0, floor(top - marginY).toInt()),
        min(display.width, ceil(right + marginX).toInt()), min(display.height, ceil(bottom + marginY).toInt()))
    val area = EditGeometry.toSource(shown, source.width, source.height, orientation)
    return EditorAreaRequest(area, (area.width * fit.scale).roundToInt(), (area.height * fit.scale).roundToInt())
}

private const val SHARP_ENOUGH = 1.05f
private const val AREA_MARGIN = 0.1f
private const val HOLD_DELAY_MS = 120L

internal suspend fun PointerInputScope.previewGestures(onePointer: () -> Boolean, onHold: ((Boolean) -> Unit)?,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var holding = false
        var transforming = false
        var travelled = Offset.Zero
        var event = withTimeoutOrNull(HOLD_DELAY_MS) { awaitPointerEvent() }
        if (event == null && onHold != null && !down.isConsumed) {
            holding = true
            onHold(true)
        }
        try {
            while (true) {
                val current = event ?: awaitPointerEvent()
                event = null
                if (current.changes.none { it.pressed }) break
                if (current.changes.any { it.isConsumed }) {
                    if (transforming) continue
                    break
                }
                val pressed = current.changes.count { it.pressed }
                val zoom = current.calculateZoom()
                val pan = current.calculatePan()
                if (!transforming) {
                    travelled += pan
                    val pinch = pressed >= 2 && (abs(zoom - 1f) > 0.02f || travelled.getDistance() > viewConfiguration.touchSlop)
                    val drag = pressed == 1 && onePointer() && travelled.getDistance() > viewConfiguration.touchSlop
                    if (pinch || drag) {
                        transforming = true
                        if (holding) {
                            holding = false
                            onHold?.invoke(false)
                        }
                    }
                }
                if (transforming && (pressed >= 2 || onePointer())) {
                    onTransform(current.calculateCentroid(useCurrent = true), pan, zoom)
                    current.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } finally {
            if (holding) onHold?.invoke(false)
        }
    }
}

@Composable
internal fun ZoomBar(zoom: PreviewZoom, scale: Float, largest: Float, onZoom: (PreviewZoom) -> Unit, modifier: Modifier = Modifier,
    always: Boolean = false) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getPercentInstance(locale) }
    val percent = ltrIsolated(format.format(scale.toDouble()))
    val level = stringResource(R.string.editor_zoom_level, percent)
    Row(modifier.padding(2.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).testTag("editor-zoom"),
        verticalAlignment = Alignment.CenterVertically) {
        if (zoom.zoomed || always) {
            ZoomButton(Icons.Outlined.ZoomOut, stringResource(R.string.editor_zoom_out), level, zoom.zoomed, "editor-zoom-out") {
                onZoom(zoom.stepped(false, largest))
            }
            val fit = stringResource(R.string.editor_zoom_fit)
            MjTooltip(fit) {
                Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(CircleShape).clickable(enabled = zoom.zoomed, role = Role.Button) { onZoom(PreviewZoom.FIT) }
                    .testTag("editor-zoom-fit").semantics { contentDescription = fit; stateDescription = level }.padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center) {
                    Text(percent, Modifier.clearAndSetSemantics { }, color = Color.White, style = numberStyle(), maxLines = 1)
                }
            }
        }
        ZoomButton(Icons.Outlined.ZoomIn, stringResource(R.string.editor_zoom_in), level, zoom.factor < largest - 0.001f,
            "editor-zoom-in") { onZoom(zoom.stepped(true, largest)) }
    }
}

@Composable
private fun ZoomButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, level: String, enabled: Boolean, tag: String,
    onClick: () -> Unit) {
    MjTooltip(label) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag).semantics {
            contentDescription = label
            stateDescription = level
        }, colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))) {
            Icon(icon, null)
        }
    }
}
