package com.mudlej.mjgallery.media.edit

data class ImagePoint(val x: Float, val y: Float)

data class ImageRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

data class ContentHash(val hex: String) {
    init {
        require(hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

data class EditWarp(val straighten: Int = 0, val vertical: Int = 0, val horizontal: Int = 0) {
    val isIdentity: Boolean get() = this == NONE

    companion object {
        const val STRAIGHTEN_LIMIT = 450
        val NONE = EditWarp()
    }
}

data class EditDetail(val sharpness: Int = 0, val clarity: Int = 0, val noiseReduction: Int = 0) {
    val isIdentity: Boolean get() = this == NONE

    companion object {
        val NONE = EditDetail()
    }
}

data class EditFinish(val vignette: Int = 0, val grain: Int = 0, val grainSeed: Long = 0) {
    val isIdentity: Boolean get() = vignette == 0 && grain == 0

    companion object {
        val NONE = EditFinish()
    }
}

// Saved by ordinal; append new values only.
enum class EditShape { RECTANGLE, ELLIPSE, STROKE }

// Saved by ordinal; append new values only.
enum class HideStyle { REDACT, PIXELATE, BLUR }

data class HideArea(
    val id: Long,
    val shape: EditShape,
    val frame: ImageRect,
    val style: HideStyle,
    val strength: Int = 0,
    val color: Int = OPAQUE_BLACK,
    val points: ContentHash? = null,
    val width: Float = 0f,
)

// Saved by ordinal; append new values only.
enum class MarkKind { PEN, HIGHLIGHTER, LINE, ARROW, RECTANGLE, ELLIPSE, TEXT, PICTURE }

sealed interface MarkItem {
    val id: Long
    val kind: MarkKind
    val color: Int
}

data class StrokeMark(
    override val id: Long,
    val highlighter: Boolean,
    val points: ContentHash,
    val bounds: ImageRect,
    val width: Float,
    override val color: Int,
) : MarkItem {
    override val kind: MarkKind get() = if (highlighter) MarkKind.HIGHLIGHTER else MarkKind.PEN
}

data class LineMark(
    override val id: Long,
    val arrow: Boolean,
    val start: ImagePoint,
    val end: ImagePoint,
    val width: Float,
    override val color: Int,
) : MarkItem {
    override val kind: MarkKind get() = if (arrow) MarkKind.ARROW else MarkKind.LINE
}

data class ShapeMark(
    override val id: Long,
    val shape: EditShape,
    val frame: ImageRect,
    val width: Float,
    override val color: Int,
) : MarkItem {
    override val kind: MarkKind get() = if (shape == EditShape.ELLIPSE) MarkKind.ELLIPSE else MarkKind.RECTANGLE
}

// Saved by ordinal; append new values only.
enum class TextLook { PLAIN, PLATE, OUTLINE }

// Saved by ordinal; append new values only.
enum class MarkTextAlign { START, CENTER, END }

data class TextMark(
    override val id: Long,
    val body: ContentHash,
    val center: ImagePoint,
    val size: Float,
    override val color: Int,
    val font: String = "",
    val look: TextLook = TextLook.PLAIN,
    val align: MarkTextAlign = MarkTextAlign.CENTER,
    val upright: EditOrientation = EditOrientation(),
) : MarkItem {
    override val kind: MarkKind get() = MarkKind.TEXT
}

data class PictureMark(
    override val id: Long,
    val content: ContentHash,
    val frame: ImageRect,
    val pixels: PixelSize,
    val upright: EditOrientation = EditOrientation(),
) : MarkItem {
    override val kind: MarkKind get() = MarkKind.PICTURE
    override val color: Int get() = OPAQUE_BLACK
}

data class ErasePatch(val id: Long, val frame: EditCrop, val content: ContentHash)

enum class EditPart { WARP, DETAIL, FINISH, HIDES, MARKS, PATCHES }

internal val STILL_BUILT_PARTS: Set<EditPart> = setOf(EditPart.WARP, EditPart.DETAIL, EditPart.FINISH, EditPart.HIDES, EditPart.MARKS)

internal fun stillRecipeRefusal(recipe: EditRecipe): EditError? =
    if ((recipe.parts - STILL_BUILT_PARTS).isEmpty()) null else EditError(EditFailure.UNSUPPORTED)

val EditRecipe.contentReferences: Set<ContentHash> get() = buildSet {
    marks.forEach { mark ->
        when (mark) {
            is StrokeMark -> add(mark.points)
            is TextMark -> add(mark.body)
            is PictureMark -> add(mark.content)
            is LineMark, is ShapeMark -> Unit
        }
    }
    patches.forEach { add(it.content) }
    hides.forEach { area -> area.points?.let(::add) }
}

const val OPAQUE_BLACK: Int = -0x1000000
