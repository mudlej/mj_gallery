package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.NorthEast
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.MarkPictures
import com.mudlej.mjgallery.media.edit.MarkTextBody
import com.mudlej.mjgallery.media.edit.MarkTextMeasure
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.TextExtent
import com.mudlej.mjgallery.media.edit.TextMark
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class MarkupMode(val icon: ImageVector, @StringRes val label: Int) {
    PEN(Icons.Outlined.Draw, R.string.editor_mark_pen),
    HIGHLIGHTER(Icons.Outlined.BorderColor, R.string.editor_mark_highlighter),
    LINE(Icons.Outlined.HorizontalRule, R.string.editor_mark_line),
    ARROW(Icons.Outlined.NorthEast, R.string.editor_mark_arrow),
    RECTANGLE(Icons.Outlined.CropSquare, R.string.editor_mark_rectangle),
    ELLIPSE(Icons.Outlined.Circle, R.string.editor_mark_ellipse),
    TEXT(Icons.Outlined.TextFields, R.string.editor_mark_text);

    val freehand: Boolean get() = this == PEN || this == HIGHLIGHTER
    val dragged: Boolean get() = this == LINE || this == ARROW || this == RECTANGLE || this == ELLIPSE
}

internal enum class MarkColour(val argb: Int, @StringRes val label: Int) {
    WHITE(-0x1, R.string.editor_colour_white),
    BLACK(-0x1000000, R.string.editor_colour_black),
    RED(-0x1ac6cb, R.string.editor_colour_red),
    ORANGE(-0x47400, R.string.editor_colour_orange),
    YELLOW(-0x227cb, R.string.editor_colour_yellow),
    GREEN(-0xbc5fb9, R.string.editor_colour_green),
    BLUE(-0xe1771b, R.string.editor_colour_blue),
    PURPLE(-0x71db56, R.string.editor_colour_purple);

    companion object {
        fun of(argb: Int): MarkColour? = entries.firstOrNull { it.argb == argb }
    }
}

internal enum class MarkWidth(val fraction: Float, @StringRes val label: Int) {
    THIN(0.004f, R.string.editor_mark_thin),
    MEDIUM(0.008f, R.string.editor_mark_medium),
    THICK(0.016f, R.string.editor_mark_thick),
    THICKER(0.032f, R.string.editor_mark_thicker),
    THICKEST(0.064f, R.string.editor_mark_thickest);

    fun of(mode: MarkupMode): Float = if (mode == MarkupMode.HIGHLIGHTER) fraction * HIGHLIGHTER else fraction

    companion object {
        const val HIGHLIGHTER = 3f
    }
}

@Stable
internal class MarkTexts(private val measure: MarkTextMeasure) {
    val bodies = mutableStateMapOf<ContentHash, MarkTextBody>()
    private val extents = mutableStateMapOf<Pair<ContentHash, String>, TextExtent>()

    fun extent(mark: TextMark): TextExtent? = extents[mark.body to mark.font]

    suspend fun load(marks: List<MarkItem>, model: EditorViewModel) {
        for (mark in marks.filterIsInstance<TextMark>()) {
            try {
                val body = bodies[mark.body] ?: model.contents.read(mark.body)?.let(MarkTextBody::decode)?.also { bodies[mark.body] = it } ?: continue
                if (extents[mark.body to mark.font] == null) {
                    extents[mark.body to mark.font] = withContext(Dispatchers.Default) { measure.extent(body, mark.font) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                continue
            } catch (_: OutOfMemoryError) {
                continue
            }
        }
    }
}

@Stable
internal class MarkupState(
    val model: EditorViewModel,
    val recipe: EditRecipe,
    val picture: PixelSize,
    val texts: MarkTexts,
    val pictures: MarkPictures,
    private val modeState: MutableState<MarkupMode>,
    private val colourState: MutableState<MarkColour>,
    private val widthState: MutableState<MarkWidth>,
    private val selectedState: MutableState<Long?>,
    val text: MarkTextDraft,
) {
    var mode: MarkupMode
        get() = modeState.value
        set(value) {
            modeState.value = value
            selectedState.value = null
        }
    var colour: MarkColour by colourState
    var width: MarkWidth by widthState
    var selectedId: Long? by selectedState

    val selected: MarkItem? get() = selectedId?.let { id -> recipe.marks.firstOrNull { it.id == id } }

    val view: MarkView get() = MarkView(picture, recipe.orientation, recipe.warp)

    fun box(mark: MarkItem) = MarkupEdits.box(mark, picture, (mark as? TextMark)?.let(texts::extent))

    fun commit(transform: (EditRecipe) -> EditRecipe) {
        model.change(transform)
        model.finishChange()
    }

    fun add(select: Boolean = true, make: (id: Long) -> MarkItem): Long? {
        val recipe = model.state.value.recipe ?: return null
        val mark = make(MarkupEdits.nextId(recipe))
        commit { MarkupEdits.added(it, mark) }
        if (select && !mark.isStroke) selectedId = mark.id
        return mark.id
    }

    private val MarkItem.isStroke: Boolean get() = this is com.mudlej.mjgallery.media.edit.StrokeMark
}

internal val markupTool = PhotoTool(EditorTool("markup"), Icons.Outlined.Gesture, R.string.editor_tool_markup) { state, model ->
    val mode = rememberSaveable { mutableStateOf(MarkupMode.PEN) }
    val colour = rememberSaveable { mutableStateOf(MarkColour.RED) }
    val width = rememberSaveable { mutableStateOf(MarkWidth.MEDIUM) }
    val selected = rememberSaveable { mutableStateOf<Long?>(null) }
    val draft = rememberMarkTextDraft()
    val context = LocalContext.current
    val fonts = remember { EditorMarkFonts(context.applicationContext) }
    val texts = remember { MarkTexts(MarkTextMeasure(fonts)) }
    val pictures = remember { MarkPictures(model.contents, fonts) }
    val recipe = state.recipe
    val source = state.source
    LaunchedEffect(recipe?.marks) { recipe?.let { texts.load(it.marks, model) } }
    val placed by model.placed.collectAsState()
    LaunchedEffect(placed) {
        placed?.let {
            selected.value = it
            model.placedShown()
        }
    }
    val markup = if (recipe == null || source == null) null else
        MarkupState(model, recipe, PixelSize(source.width, source.height), texts, pictures, mode, colour, width, selected, draft)
    object : PhotoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            markup?.let { MarkupPanel(it) }
            markup?.let { MarkTextDialog(it) }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) {
            markup?.let { MarkupOverlay(it, display, crop) }
        }
    }
}
