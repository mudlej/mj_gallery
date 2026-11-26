package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoSavePlan
import com.mudlej.mjgallery.media.edit.VideoSource
import com.mudlej.mjgallery.media.edit.minimumTrimMs
import kotlin.math.min

enum class VideoEditorTool { TRIM, CROP, AUDIO }

data class VideoEditorState(
    val item: EditSubject? = null,
    val load: EditorLoad = EditorLoad.Loading,
    val source: VideoSource? = null,
    val recipe: EditRecipe? = null,
    val tool: VideoEditorTool = VideoEditorTool.TRIM,
    val aspect: EditorAspect = EditorAspect.FREE,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val commit: EditorCommitStage = EditorCommitStage.None,
    val warnings: Set<EditWarning> = emptySet(),
    val output: VideoSavePlan? = null,
    val preparingSave: Boolean = false,
    val confirmingDiscard: Boolean = false,
    val message: EditorMessage? = null,
    val exit: EditorExit? = null,
    val replaceLocation: ReplaceLocation = ReplaceLocation.NONE,
    val metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
    val replace: ReplaceOffer = ReplaceOffer.Checking,
) {
    val trim: VideoEdit? get() = recipe?.video

    val changed: Boolean get() {
        val source = source ?: return false
        return recipe?.isIdentity(source) == false
    }

    val displayCrop: EditCrop? get() {
        val source = source ?: return null
        val recipe = recipe ?: return null
        return EditGeometry.toDisplay(recipe.crop, source.width, source.height, recipe.orientation)
    }

    val displaySize: PixelSize? get() = source?.let { source ->
        recipe?.let { EditGeometry.displaySize(source.width, source.height, it.orientation) }
    }

    val busy: Boolean get() = preparingSave || commit.busy

    val canSave: Boolean get() = changed && load == EditorLoad.Ready && commit == EditorCommitStage.None && !preparingSave
}

internal fun VideoSource.minimumLengthMs(): Long = min(minimumTrimMs(frameDurationMs), durationMs)

internal fun VideoSource.fullRecipe(): EditRecipe = EditRecipe(EditCrop(0, 0, width, height), video = VideoEdit(0, durationMs))

private const val VIDEO_RECIPE_LONGS = 11

internal fun EditorEntry.toVideoLongs(): LongArray {
    val video = checkNotNull(recipe.video)
    return with(recipe) {
        longArrayOf(crop.left.toLong(), crop.top.toLong(), crop.right.toLong(), crop.bottom.toLong(),
            orientation.quarterTurns.toLong(), if (orientation.mirrored) 1 else 0,
            video.trimStartMs, video.trimEndMs, if (video.muted) 1 else 0, video.volume.toLong(), aspect.ordinal.toLong())
    }
}

internal fun List<EditorEntry>.toVideoLongs(): LongArray = LongArray(size * VIDEO_RECIPE_LONGS).also { out ->
    forEachIndexed { index, entry -> entry.toVideoLongs().copyInto(out, index * VIDEO_RECIPE_LONGS) }
}

internal fun LongArray.toVideoRecipes(source: VideoSource): List<EditorEntry>? {
    if (size % VIDEO_RECIPE_LONGS != 0) return null
    return (0 until size / VIDEO_RECIPE_LONGS).map { index ->
        copyOfRange(index * VIDEO_RECIPE_LONGS, (index + 1) * VIDEO_RECIPE_LONGS).toVideoRecipe(source) ?: return null
    }
}

internal fun LongArray.toVideoRecipe(source: VideoSource): EditorEntry? {
    if (size != VIDEO_RECIPE_LONGS) return null
    if (this[0] < 0 || this[1] < 0 || this[2] > source.width || this[3] > source.height) return null
    if (this[2] <= this[0] || this[3] <= this[1]) return null
    if (this[4] !in 0..3 || this[5] !in 0..1 || this[8] !in 0..1 || this[9] !in 0..VIDEO_MAX_VOLUME) return null
    if (this[6] < 0 || this[7] > source.durationMs || this[7] - this[6] < source.minimumLengthMs()) return null
    val aspect = EditorAspect.entries.getOrNull(this[10].toInt()) ?: return null
    return EditorEntry(EditRecipe(EditCrop(this[0].toInt(), this[1].toInt(), this[2].toInt(), this[3].toInt()),
        EditOrientation(this[4].toInt(), this[5] == 1L), video = VideoEdit(this[6], this[7], this[8] == 1L, this[9].toInt())), aspect)
}
