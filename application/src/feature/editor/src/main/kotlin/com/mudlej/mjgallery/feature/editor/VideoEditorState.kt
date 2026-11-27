package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoSavePlan
import com.mudlej.mjgallery.media.edit.VideoSource
import com.mudlej.mjgallery.media.edit.VideoSpeed
import com.mudlej.mjgallery.media.edit.minimumTrimMs
import kotlin.math.min

@JvmInline
value class VideoEditorTool(val id: String) {
    companion object {
        val TRIM = VideoEditorTool("trim")
        val CROP = VideoEditorTool("crop")
        val AUDIO = VideoEditorTool("audio")
        val SPEED = VideoEditorTool("speed")
        val ADJUST = VideoEditorTool("adjust")
    }
}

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
    val part: Int = 0,
    val parted: Boolean = false,
    val frameSaving: Boolean = false,
) {
    val trim: VideoEdit? get() = recipe?.video

    val parts: List<TrimSpan>? get() = trim?.parts?.map { TrimSpan(it.startMs, it.endMs) }

    val chosen: TrimSpan? get() = parts?.let { it.getOrNull(part) ?: it.firstOrNull() }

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

    val busy: Boolean get() = preparingSave || commit.busy || frameSaving

    val canSave: Boolean get() = changed && load == EditorLoad.Ready && commit == EditorCommitStage.None && !preparingSave && !frameSaving

    val canSaveFrame: Boolean get() = load == EditorLoad.Ready && commit == EditorCommitStage.None && !preparingSave && !frameSaving

    val resultLengthMs: Long? get() = trim?.let { it.speed.outputUs(it.lengthMs * 1000) / 1000 }

    fun allows(speed: VideoSpeed): Boolean {
        val source = source ?: return false
        val minimum = if (speed == VideoSpeed.NORMAL) source.minimumLengthMs(speed) else minimumTrimMs(source.frameDurationMs, speed)
        return trim?.parts?.all { it.lengthMs >= minimum } ?: false
    }
}

internal fun VideoSource.minimumLengthMs(speed: VideoSpeed = VideoSpeed.NORMAL): Long = min(minimumTrimMs(frameDurationMs, speed), durationMs)

internal fun VideoSource.fullRecipe(): EditRecipe = EditRecipe(EditCrop(0, 0, width, height), video = VideoEdit(0, durationMs))
