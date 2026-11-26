package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.File

const val EDIT_RECIPE_VERSION = 1
const val EDIT_ADJUSTMENT_LIMIT = 100

data class EditOrientation(val quarterTurns: Int = 0, val mirrored: Boolean = false) {
    init {
        require(quarterTurns in 0..3)
    }

    val swapsAxes: Boolean get() = quarterTurns % 2 == 1
    val isIdentity: Boolean get() = quarterTurns == 0 && !mirrored

    fun rotatedClockwise() = copy(quarterTurns = (quarterTurns + 1) % 4)
    fun rotatedCounterClockwise() = copy(quarterTurns = (quarterTurns + 3) % 4)
    fun flippedHorizontally() = EditOrientation((4 - quarterTurns) % 4, !mirrored)
    fun flippedVertically() = EditOrientation((6 - quarterTurns) % 4, !mirrored)
}

data class EditCrop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun isFull(sourceWidth: Int, sourceHeight: Int) =
        left == 0 && top == 0 && right == sourceWidth && bottom == sourceHeight
}

data class ToneColor(
    val exposure: Int = 0,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val highlights: Int = 0,
    val shadows: Int = 0,
    val blackPoint: Int = 0,
    val saturation: Int = 0,
    val vibrance: Int = 0,
    val warmth: Int = 0,
    val tint: Int = 0,
) {
    val isIdentity: Boolean get() = this == IDENTITY

    companion object {
        val IDENTITY = ToneColor()
    }
}

data class EditRecipe(
    val crop: EditCrop,
    val orientation: EditOrientation = EditOrientation(),
    val tone: ToneColor = ToneColor.IDENTITY,
    val version: Int = EDIT_RECIPE_VERSION,
    val video: VideoEdit? = null,
    val warp: EditWarp = EditWarp.NONE,
    val detail: EditDetail = EditDetail.NONE,
    val finish: EditFinish = EditFinish.NONE,
    val hides: List<HideArea> = emptyList(),
    val marks: List<MarkItem> = emptyList(),
    val patches: List<ErasePatch> = emptyList(),
) {
    val parts: Set<EditPart> get() = buildSet {
        if (!warp.isIdentity) add(EditPart.WARP)
        if (!detail.isIdentity) add(EditPart.DETAIL)
        if (!finish.isIdentity) add(EditPart.FINISH)
        if (hides.isNotEmpty()) add(EditPart.HIDES)
        if (marks.isNotEmpty()) add(EditPart.MARKS)
        if (patches.isNotEmpty()) add(EditPart.PATCHES)
    }

    private val partsIdentity: Boolean get() = warp.isIdentity && detail.isIdentity && finish.isIdentity &&
        hides.isEmpty() && marks.isEmpty() && patches.isEmpty()

    fun isIdentity(sourceWidth: Int, sourceHeight: Int) =
        crop.isFull(sourceWidth, sourceHeight) && orientation.isIdentity && tone.isIdentity && partsIdentity

    fun isIdentity(source: VideoSource) =
        isIdentity(source.width, source.height) && (video == null || video.isIdentity(source.durationMs))
}

enum class EditFailure {
    UNSUPPORTED, UNREADABLE, SOURCE_CHANGED, NO_MEMORY, NO_SPACE, ENCODE_FAILED, VERIFY_FAILED, UNDECODABLE, AUDIO_UNDECODABLE,
}

data class EditError(val failure: EditFailure, val requiredBytes: Long = 0, val availableBytes: Long = 0)

enum class EditWarning {
    FORMAT_CONVERSION,
    HDR_NOT_KEPT,
    MOTION_NOT_KEPT,
    DEPTH_REDUCED,
    EXTRA_METADATA_NOT_KEPT,
    LOCATION_NOT_READABLE,
    COLOURS_REDUCED,
    EXTRA_BLOCKS_NOT_KEPT,
    VIDEO_REENCODED,
    AUDIO_REENCODED,
    DATE_NOT_KEPT,
    LOCATION_NOT_KEPT,
    TRANSPARENCY_AS_PNG,
    TRANSPARENCY_NOT_KEPT,
    SPEED_REENCODED,
    FRAMES_DROPPED,
}

data class StillSource(
    val width: Int,
    val height: Int,
    val sourceMimeType: String,
    val outputMimeType: String,
    val outputExtension: String,
    val warnings: Set<EditWarning>,
    val jpegOnFailure: Boolean = false,
    val oddSizes: Boolean = true,
    val maxSide: Int = Int.MAX_VALUE,
) {
    val sameFormat: Boolean get() = sourceMimeType == outputMimeType

    fun plan(recipe: EditRecipe, choice: StillOutputChoice = StillOutputChoice.PLANNED): StillOutputPlan {
        val size = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
        if (!jpegOnFailure || !jpegInstead(size.width, size.height, choice, oddSizes, maxSide)) {
            return StillOutputPlan(outputMimeType, outputExtension, warnings)
        }
        return StillOutputPlan(JPEG_MIME_TYPE, JPEG_EXTENSION, warnings + EditWarning.FORMAT_CONVERSION)
    }
}

enum class StillOutputChoice { PLANNED, JPEG }

data class StillOutputPlan(val mimeType: String, val extension: String, val warnings: Set<EditWarning>)

internal fun jpegInstead(width: Int, height: Int, choice: StillOutputChoice, oddSizes: Boolean, maxSide: Int): Boolean =
    choice == StillOutputChoice.JPEG || (!oddSizes && (width % 2 == 1 || height % 2 == 1)) || maxOf(width, height) > maxSide

private const val JPEG_MIME_TYPE = "image/jpeg"
private const val JPEG_EXTENSION = "jpg"

data class StagedEdit(
    val file: File,
    val mimeType: String,
    val extension: String,
    val width: Int,
    val height: Int,
    val bytes: Long,
    val sha256: String,
    val metadata: EditMetadataPolicy,
    val pictures: VideoPictures? = null,
)

interface StillEditSession : AutoCloseable {
    val source: StillSource
    val original: Bitmap

    suspend fun render(recipe: EditRecipe, finish: Boolean = true): Bitmap

    suspend fun renderDraft(recipe: EditRecipe, finish: Boolean = true): Bitmap = render(recipe, finish)

    suspend fun renderArea(recipe: EditRecipe, area: EditCrop, width: Int, height: Int, finish: Boolean = true): StillAreaView? = null

    fun leaveArea() = Unit

    suspend fun renderLooks(recipe: EditRecipe, looks: List<EditRecipe>, side: Int): List<Bitmap> = emptyList()

    fun useContents(contents: EditContents) = Unit
}

class StillAreaView(val area: EditCrop, val bitmap: Bitmap, val original: Bitmap)

fun stillPreviewKey(recipe: EditRecipe, finish: Boolean): Any = StillPipeline.key(recipe, finish)

interface StillEditEngine {
    fun supports(mimeType: String): Boolean

    suspend fun open(subject: EditSubject, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession>

    suspend fun open(item: MediaTile, maxPreviewWidth: Int, maxPreviewHeight: Int) =
        open(EditSubject.Library(item), maxPreviewWidth, maxPreviewHeight)

    suspend fun export(subject: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy,
        output: StillOutputChoice = StillOutputChoice.PLANNED, onProgress: (Int?) -> Unit = {}): Either<EditError, StagedEdit>

    suspend fun export(item: MediaTile, recipe: EditRecipe, metadata: EditMetadataPolicy,
        output: StillOutputChoice = StillOutputChoice.PLANNED, onProgress: (Int?) -> Unit = {}) =
        export(EditSubject.Library(item), recipe, metadata, output, onProgress)

    suspend fun export(subject: EditSubject, recipe: EditRecipe, contents: EditContents, metadata: EditMetadataPolicy,
        output: StillOutputChoice = StillOutputChoice.PLANNED, onProgress: (Int?) -> Unit = {}): Either<EditError, StagedEdit> =
        export(subject, recipe, metadata, output, onProgress)

    suspend fun discard(staged: StagedEdit)
}

interface EditKeepAlive {
    fun acquire(): AutoCloseable
}
