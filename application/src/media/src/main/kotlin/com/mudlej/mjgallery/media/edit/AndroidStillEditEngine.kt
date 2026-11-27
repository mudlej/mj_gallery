package com.mudlej.mjgallery.media.edit

import android.content.Context
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@Singleton
internal class AndroidStillEditEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    fonts: Optional<MarkFonts> = Optional.empty(),
) : StillEditEngine {
    private val core = StillEditCore(context, fonts.orElse(MarkFonts.PHONE))
    private val subjects = EditSubjectReads(context)

    override fun supports(mimeType: String): Boolean = mimeType.lowercase() in SUPPORTED

    override suspend fun open(subject: EditSubject, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession> {
        if (subject.kind != MediaKind.IMAGE) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        return core.open(uri, subjects.original(subject, uri), maxPreviewWidth, maxPreviewHeight)
    }

    override suspend fun export(subject: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy, output: StillOutputChoice,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> = export(subject, recipe, EditContents.NONE, metadata, output, onProgress)

    override suspend fun export(subject: EditSubject, recipe: EditRecipe, contents: EditContents, metadata: EditMetadataPolicy,
        output: StillOutputChoice, onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        if (subject.kind != MediaKind.IMAGE) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        val row = subjects.state(subject)
        subjects.check(subject, row)?.let { return it.left() }
        val progress = MutableStateFlow<Int?>(null)
        return coroutineScope {
            val work = async {
                core.export(uri, subjects.original(subject, uri), recipe, row?.dateTaken, metadata, output, contents,
                    { progress.value = it; onProgress(it) }) {
                    subjects.unchanged(subject)
                }
            }
            val running = EditExports.begin(context, work, progress.asStateFlow(), photo = true)
            try {
                work.await()
            } finally {
                EditExports.end(running)
            }
        }
    }

    override suspend fun discard(staged: StagedEdit) = withContext(Dispatchers.IO) { core.discard(staged.file) }

    private companion object {
        val SUPPORTED = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif")
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class StillEditModule {
    @Binds abstract fun bindStillEditEngine(engine: AndroidStillEditEngine): StillEditEngine

    @Binds abstract fun bindPictureImport(import: AndroidPictureImport): PictureImport

    @BindsOptionalOf abstract fun markFonts(): MarkFonts
}
