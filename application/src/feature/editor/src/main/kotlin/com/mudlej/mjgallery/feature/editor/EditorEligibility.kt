package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EditorEligibility @Inject constructor(private val animated: AnimatedEditEngine) {
    private data class Version(val source: Any, val generation: Long, val size: Long)

    private val known = object : LinkedHashMap<Version, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Version, Boolean>) = size > REMEMBERED
    }

    suspend fun canEdit(item: MediaTile): Boolean = canEdit(EditSubject.Library(item))

    suspend fun canEdit(subject: EditSubject): Boolean = editable(subject) || animatedEditable(subject)

    fun animatedEditor(item: MediaTile): Boolean = animatedEditor(EditSubject.Library(item))

    fun animatedEditor(subject: EditSubject): Boolean = subject.kind == MediaKind.IMAGE && animated.supports(subject.mimeType)

    suspend fun animatedEditable(item: MediaTile): Boolean = animatedEditable(EditSubject.Library(item))

    suspend fun animatedEditable(subject: EditSubject): Boolean {
        if (!animatedEditor(subject)) return false
        val version = when (subject) {
            is EditSubject.Library -> Version(subject.tile.key, subject.tile.generationModified, subject.tile.size)
            is EditSubject.Imported -> Version(subject.path, subject.modifiedMillis, subject.size)
        }
        synchronized(known) { known[version] }?.let { return it }
        val answer = animated.probe(subject).isRight()
        synchronized(known) { known[version] = answer }
        return answer
    }

    private companion object {
        const val REMEMBERED = 64
    }
}
