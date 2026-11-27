package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideRules
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StrokePoints
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val hideTool = PhotoTool(EditorTool("hide"), Icons.Outlined.HideImage, R.string.editor_tool_hide) { state, model ->
    var chosen by rememberSaveable { mutableLongStateOf(NO_AREA) }
    var edge by rememberSaveable { mutableStateOf(CropEdge.LEFT) }
    var placing by rememberSaveable { mutableStateOf(false) }
    var style by rememberSaveable { mutableStateOf(HideStyle.BLUR) }
    var shape by rememberSaveable { mutableStateOf(EditShape.STROKE) }
    var color by rememberSaveable { mutableStateOf(HideColor.BLACK) }
    var strength by rememberSaveable { mutableIntStateOf(0) }
    val actions = remember(model) { HideActions(model) }
    val selected = state.recipe?.hides.orEmpty().firstOrNull { it.id == chosen }
    val stage = HideStage(selected, {
        if (it != chosen) placing = false
        chosen = it ?: NO_AREA
    }, edge, { edge = it }, actions, HideChoice(style, shape, color, strength), {
        style = it.style
        shape = it.shape
        color = it.color
        strength = it.strength
    }, placing && selected != null, { placing = it })
    object : PhotoToolController {
        override val wholePicture = true

        @Composable
        override fun Panel() = EditorHidePanel(state, stage)

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) {
            HideOverlay(state, display, crop, stage)
            if (stage.placing) HideRulers(state, display, stage)
        }
    }
}

internal data class HideChoice(val style: HideStyle, val shape: EditShape, val color: HideColor, val strength: Int)

internal class HideStage(val selected: HideArea?, val onSelect: (Long?) -> Unit, val edge: CropEdge, val onEdge: (CropEdge) -> Unit,
    val actions: HideActions, val choice: HideChoice, val onChoice: (HideChoice) -> Unit, val placing: Boolean,
    val onPlacing: (Boolean) -> Unit)

internal class HideActions(private val model: EditorViewModel) {
    private val recipe: EditRecipe? get() = model.state.value.recipe
    private val source: PixelSize? get() = model.state.value.source?.let { PixelSize(it.width, it.height) }
    private var dragStart: Pair<Long, EditCrop>? = null

    val paths = mutableStateMapOf<ContentHash, FloatArray>()

    suspend fun load(recipe: EditRecipe) {
        for (hash in recipe.hides.mapNotNull { it.points }) {
            if (hash in paths) continue
            withContext(Dispatchers.IO) { model.contents.read(hash)?.let(StrokePoints::decode) }?.let { paths[hash] = it }
        }
    }

    fun brush(points: List<ImagePoint>, spacing: Float, choice: HideChoice, onDone: () -> Unit = {}) {
        val thinned = HideAreas.thinned(points, spacing).take(StrokePoints.MAX_POINTS)
        val (area, bytes) = HideAreas.brushed(0, thinned, choice.style, choice.strength, choice.color.argb) ?: return onDone()
        model.keepContent(bytes) { hash ->
            val current = recipe
            if (hash != null && current != null) {
                StrokePoints.decode(bytes)?.let { paths[hash] = it }
                val id = HideAreas.nextId(current)
                model.change { HideAreas.drawn(it, area.copy(id = id, points = hash)) }
                model.finishChange()
            }
            onDone()
        }
    }

    fun add(choice: HideChoice): Long? {
        val current = recipe ?: return null
        val size = source ?: return null
        val id = HideAreas.nextId(current)
        model.change { HideAreas.added(it, size, choice.shape, id, choice.style, choice.strength, choice.color.argb) }
        model.finishChange()
        return id
    }

    fun nextId(): Long? = recipe?.let(HideAreas::nextId)

    fun draw(id: Long, choice: HideChoice, fromX: Double, fromY: Double, toX: Double, toY: Double) {
        val size = source ?: return
        model.change { recipe ->
            val frame = HideAreas.spanned(fromX, fromY, toX, toY, bounds(size, recipe))
            HideAreas.drawn(recipe, HideArea(id, choice.shape, HideAreas.fromDisplay(frame, size, recipe), choice.style, choice.strength,
                choice.color.argb))
        }
    }

    fun remove(id: Long) = once { HideAreas.removed(it, id) }

    fun move(id: Long, by: Int) = once { HideAreas.moved(it, id, by) }

    fun style(id: Long, style: HideStyle) = once { HideAreas.changed(it, id) { area -> area.copy(style = style) } }

    fun shape(id: Long, shape: EditShape) = once {
        HideAreas.changed(it, id) { area -> if (area.shape == EditShape.STROKE || shape == EditShape.STROKE) area else area.copy(shape = shape) }
    }

    fun color(id: Long, color: HideColor) = once { HideAreas.changed(it, id) { area -> area.copy(color = color.argb) } }

    fun strength(id: Long, value: Int) = model.change {
        HideAreas.changed(it, id) { area -> area.copy(strength = value.coerceIn(0, HideRules.STRENGTH_LIMIT)) }
    }

    fun done() {
        dragStart = null
        model.finishChange()
    }

    fun edge(id: Long, edge: CropEdge, value: Int) {
        val size = source ?: return
        model.change { recipe ->
            val area = recipe.hides.firstOrNull { it.id == id } ?: return@change recipe
            val display = HideAreas.display(area, size, recipe)
            val moved = HideAreas.edge(display, edge, value, HideAreas.Limits.of(area, size, bounds(size, recipe)))
            HideAreas.changed(recipe, id) { HideAreas.placed(it, moved, size, recipe) }
        }
    }

    fun nudge(id: Long, edge: CropEdge, delta: Int) {
        val current = recipe ?: return
        val size = source ?: return
        val area = current.hides.firstOrNull { it.id == id } ?: return
        val rect = HideAreas.display(area, size, current)
        edge(id, edge, when (edge) {
            CropEdge.LEFT -> rect.left
            CropEdge.TOP -> rect.top
            CropEdge.RIGHT -> rect.right
            CropEdge.BOTTOM -> rect.bottom
        } + delta)
    }

    fun drag(id: Long, handle: CropHandle, dx: Float, dy: Float) {
        val current = recipe ?: return
        val size = source ?: return
        val area = current.hides.firstOrNull { it.id == id } ?: return
        val start = dragStart?.takeIf { it.first == id }?.second ?: HideAreas.display(area, size, current).also { dragStart = id to it }
        val moved = HideAreas.dragged(start, handle, dx.roundToInt(), dy.roundToInt(), HideAreas.Limits.of(area, size, bounds(size, current)))
        model.change { recipe -> HideAreas.changed(recipe, id) { HideAreas.placed(it, moved, size, recipe) } }
    }

    private fun bounds(size: PixelSize, recipe: EditRecipe): PixelSize =
        com.mudlej.mjgallery.media.edit.EditGeometry.displaySize(size.width, size.height, recipe.orientation)

    private fun once(change: (EditRecipe) -> EditRecipe) {
        model.change(change)
        model.finishChange()
    }
}

@Composable
internal fun HideSaveNote(facts: SaveFacts) {
    if (facts.hidden.isEmpty()) return
    val converts = (facts.replace as? ReplaceOffer.Available)?.mode == EditCommitMode.CONVERT
    Row(Modifier.testTag("editor-hide-note"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.HideImage, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.editor_hide_note_copy), style = MaterialTheme.typography.bodyMedium)
            if (converts) Text(stringResource(R.string.editor_hide_note_trash), style = MaterialTheme.typography.bodyMedium)
            if (facts.hidden.any { it != HideStyle.REDACT }) Text(stringResource(R.string.editor_hide_note_checked),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val NO_AREA = -1L
