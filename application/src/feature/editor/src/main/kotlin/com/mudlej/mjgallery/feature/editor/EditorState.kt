package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillAreaView
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.StillOutputPlan
import com.mudlej.mjgallery.media.edit.StillSource
import com.mudlej.mjgallery.media.edit.ToneColor

@JvmInline
value class EditorTool(val id: String) {
    companion object {
        val CROP = EditorTool("crop")
        val ADJUST = EditorTool("adjust")
    }
}

internal fun restoredToolId(id: String): String = if (id == "light" || id == "colour" || id == "detail") "adjust" else id

enum class EditorAspect(val width: Int, val height: Int) {
    FREE(0, 0), ORIGINAL(0, 0), SQUARE(1, 1), R4_3(4, 3), R3_4(3, 4), R3_2(3, 2), R2_3(2, 3), R16_9(16, 9), R9_16(9, 16);

    val fixed: Boolean get() = width > 0

    val rotated: EditorAspect get() =
        if (!fixed) this else entries.firstOrNull { it.fixed && it.width == height && it.height == width } ?: this
}

enum class CropHandle { LEFT, TOP, RIGHT, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

enum class ToneField(val light: Boolean) {
    EXPOSURE(true), BRIGHTNESS(true), CONTRAST(true), HIGHLIGHTS(true), SHADOWS(true), BLACK_POINT(true),
    SATURATION(false), VIBRANCE(false), WARMTH(false), TINT(false);

    fun of(tone: ToneColor): Int = when (this) {
        EXPOSURE -> tone.exposure
        BRIGHTNESS -> tone.brightness
        CONTRAST -> tone.contrast
        HIGHLIGHTS -> tone.highlights
        SHADOWS -> tone.shadows
        BLACK_POINT -> tone.blackPoint
        SATURATION -> tone.saturation
        VIBRANCE -> tone.vibrance
        WARMTH -> tone.warmth
        TINT -> tone.tint
    }

    fun set(tone: ToneColor, value: Int): ToneColor = when (this) {
        EXPOSURE -> tone.copy(exposure = value)
        BRIGHTNESS -> tone.copy(brightness = value)
        CONTRAST -> tone.copy(contrast = value)
        HIGHLIGHTS -> tone.copy(highlights = value)
        SHADOWS -> tone.copy(shadows = value)
        BLACK_POINT -> tone.copy(blackPoint = value)
        SATURATION -> tone.copy(saturation = value)
        VIBRANCE -> tone.copy(vibrance = value)
        WARMTH -> tone.copy(warmth = value)
        TINT -> tone.copy(tint = value)
    }
}

enum class EditorLoadFailure { UNSUPPORTED, UNREADABLE, NO_MEMORY, UNDECODABLE }

sealed interface EditorLoad {
    data object Loading : EditorLoad
    data class Failed(val failure: EditorLoadFailure, val requiredBytes: Long = 0, val availableBytes: Long = 0) : EditorLoad
    data object Ready : EditorLoad
}

sealed interface EditorFailure {
    data class Export(val failure: EditFailure, val requiredBytes: Long = 0, val availableBytes: Long = 0, val jpeg: Boolean = false) :
        EditorFailure
    data class Commit(val failure: EditCommitFailure) : EditorFailure
    data object Lost : EditorFailure
}

sealed interface EditorCommitStage {
    data object None : EditorCommitStage
    data object Choosing : EditorCommitStage
    data object RequestingConsent : EditorCommitStage
    class AwaitingConsent(val sender: IntentSender, val launched: Boolean = false) : EditorCommitStage
    data class Exporting(val mode: EditCommitMode, val percent: Int? = null) : EditorCommitStage
    data class Saving(val mode: EditCommitMode) : EditorCommitStage
    data object ConsentPending : EditorCommitStage
    data class Committing(val mode: EditCommitMode, val id: OperationId) : EditorCommitStage
    data class Failed(val mode: EditCommitMode, val failure: EditorFailure, val originalKept: Boolean = true) : EditorCommitStage
    data object Removing : EditorCommitStage
    class AwaitingTrash(val sender: IntentSender, val launched: Boolean = false) : EditorCommitStage
    data class Kept(val result: EditorResult, val canTrash: Boolean,
        val notice: KeptNotice = if (canTrash) KeptNotice.NOT_MOVED else KeptNotice.CHANGED) : EditorCommitStage
}

enum class KeptNotice { NOT_MOVED, CHANGED, UNRESOLVED }

internal val EditorCommitStage.busy: Boolean get() = this is EditorCommitStage.Exporting || this is EditorCommitStage.Saving ||
    this is EditorCommitStage.Committing || this is EditorCommitStage.Removing || this is EditorCommitStage.AwaitingTrash

sealed interface ReplaceOffer {
    data object Checking : ReplaceOffer
    data class Available(val mode: EditCommitMode) : ReplaceOffer
    data class Unavailable(val reason: EditCommitFailure) : ReplaceOffer
    data object CopyOnly : ReplaceOffer
}

enum class ReplaceLocation { NONE, REQUESTED, WAITING, DENIED }

enum class EditorMessage { CONSENT_DENIED, CONSENT_UNAVAILABLE, EXPORT_CANCELLED, EDITS_NOT_RESTORED, FRAME_SAVED, FRAME_SAVED_HDR, FRAME_FAILED, MARK_NOT_KEPT, PREVIEW_FAILED,
    PICTURE_UNREADABLE, PICTURE_NO_MEMORY, PICTURE_NO_ROOM }

data class EditorState(
    val item: EditSubject? = null,
    val load: EditorLoad = EditorLoad.Loading,
    val source: StillSource? = null,
    val recipe: EditRecipe? = null,
    val tool: EditorTool = EditorTool.CROP,
    val aspect: EditorAspect = EditorAspect.FREE,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val commit: EditorCommitStage = EditorCommitStage.None,
    val confirmingDiscard: Boolean = false,
    val message: EditorMessage? = null,
    val exit: EditorExit? = null,
    val replaceLocation: ReplaceLocation = ReplaceLocation.NONE,
    val metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
    val replace: ReplaceOffer = ReplaceOffer.Checking,
    val output: StillOutputChoice = StillOutputChoice.PLANNED,
) {
    val plan: StillOutputPlan? get() = source?.let { source -> recipe?.let { source.plan(it, output) } }

    val changed: Boolean get() {
        val source = source ?: return false
        return recipe?.isIdentity(source.width, source.height) == false
    }

    val displayCrop: EditCrop? get() {
        val source = source ?: return null
        val recipe = recipe ?: return null
        return EditGeometry.toDisplay(recipe.crop, source.width, source.height, recipe.orientation)
    }

    val displaySize: PixelSize? get() = source?.let { source ->
        recipe?.let { EditGeometry.displaySize(source.width, source.height, it.orientation) }
    }

    val busy: Boolean get() = commit.busy
}

data class EditorExit(val result: EditorResult?)

class EditorPreview(val bitmap: Bitmap, val original: Bitmap, val recipe: EditRecipe, val key: Any, val generation: Long,
    val area: StillAreaView? = null) {
    val tone: ToneColor get() = recipe.tone
}

data class EditorAreaRequest(val area: EditCrop, val width: Int, val height: Int)
