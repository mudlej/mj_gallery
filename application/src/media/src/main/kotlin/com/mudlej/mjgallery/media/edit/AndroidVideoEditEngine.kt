package com.mudlej.mjgallery.media.edit

import android.content.Context
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@Singleton
internal class AndroidVideoEditEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : VideoEditEngine {
    private val core = VideoEditCore(context)
    private val subjects = EditSubjectReads(context)
    private val frames = VideoFrameExport(context)

    override fun supports(mimeType: String): Boolean = mimeType.lowercase().startsWith("video/")

    override suspend fun check(subject: EditSubject): EditError? {
        if (subject.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED)
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE)
        return core.probe(uri, null).fold({ it }, { if (it.facts.videoDecodable) null else EditError(EditFailure.UNDECODABLE) })
    }

    override suspend fun open(subject: EditSubject): Either<EditError, VideoEditSession> {
        if (subject.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        return core.open(uri, subjects.original(subject, uri))
    }

    override suspend fun planSave(subject: EditSubject, recipe: EditRecipe): Either<EditError, VideoSavePlan> {
        if (subject.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        return core.planSave(uri, subjects.original(subject, uri), recipe)
    }

    override suspend fun export(subject: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        if (subject.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        subjects.unchanged(subject)?.let { return it.left() }
        val progress = MutableStateFlow<Int?>(null)
        return coroutineScope {
            val work = async {
                core.export(uri, subjects.original(subject, uri), recipe, { progress.value = it; onProgress(it) }, metadata) {
                    subjects.unchanged(subject)
                }
            }
            val running = EditExports.begin(context, work, progress.asStateFlow())
            try {
                work.await()
            } finally {
                EditExports.end(running)
            }
        }
    }

    override suspend fun exportFrame(subject: EditSubject, recipe: EditRecipe, frameUs: Long): Either<EditError, StagedFrame> {
        if (subject.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = subjects.uri(subject) ?: return EditError(EditFailure.UNREADABLE).left()
        val state = subjects.state(subject)
        subjects.check(subject, state)?.let { return it.left() }
        val source = when (subject) {
            is EditSubject.Library -> FrameSource(uri, subjects.original(subject, uri), subject.displayName, state?.dateTaken,
                subject.tile.timelineInstant)
            is EditSubject.Imported -> FrameSource(uri, subjects.original(subject, uri), subject.displayName, subject.capturedAtMillis, null)
        }
        return frames.export(source, recipe, frameUs) { subjects.unchanged(subject) }
    }

    override suspend fun discard(staged: StagedEdit) = withContext(Dispatchers.IO) {
        core.discard(staged.file)
        frames.discard(staged.file)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class VideoEditModule {
    @Binds abstract fun bindVideoEditEngine(engine: AndroidVideoEditEngine): VideoEditEngine
}
