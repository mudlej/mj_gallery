package com.mudlej.mjgallery.media.edit

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.contentUri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class SubjectState(val generation: Long, val size: Long, val dateTaken: Long?)

internal class EditSubjectReads(private val context: Context) {
    fun uri(subject: EditSubject): Uri? = when (subject) {
        is EditSubject.Library -> subject.tile.key.contentUri()
        is EditSubject.Imported -> EditInbox.file(context, subject.path)?.let(Uri::fromFile)
    }

    fun original(subject: EditSubject, uri: Uri): Uri? = when (subject) {
        is EditSubject.Imported -> uri
        is EditSubject.Library ->
            if (context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                MediaStore.setRequireOriginal(uri)
            } else null
    }

    suspend fun state(subject: EditSubject): SubjectState? = withContext(Dispatchers.IO) {
        when (subject) {
            is EditSubject.Imported -> EditInbox.file(context, subject.path)?.takeIf(File::isFile)?.let {
                SubjectState(it.lastModified(), it.length(), null)
            }
            is EditSubject.Library -> row(subject.tile.key.contentUri())
        }
    }

    fun check(subject: EditSubject, state: SubjectState?): EditError? {
        val (generation, size) = when (subject) {
            is EditSubject.Library -> subject.tile.generationModified to subject.tile.size
            is EditSubject.Imported -> subject.modifiedMillis to subject.size
        }
        return when {
            state == null -> EditError(EditFailure.UNREADABLE)
            state.generation != generation || state.size != size -> EditError(EditFailure.SOURCE_CHANGED)
            else -> null
        }
    }

    suspend fun unchanged(subject: EditSubject): EditError? = check(subject, state(subject))

    private fun row(uri: Uri): SubjectState? {
        val projection = arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_TAKEN)
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use {
                if (it.moveToFirst()) SubjectState(it.getLong(0), it.getLong(1), if (it.isNull(2)) null else it.getLong(2)) else null
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
