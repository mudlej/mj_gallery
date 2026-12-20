package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

@Singleton
class EditorEligibility @Inject constructor(private val animated: AnimatedEditEngine) {
    private data class Version(val source: Any, val generation: Long, val size: Long)

    private val opens = remembered()
    private val known = remembered()

    suspend fun canEdit(item: MediaTile): Boolean = canEdit(EditSubject.Library(item))

    suspend fun canEdit(subject: EditSubject): Boolean = if (animatedEditor(subject)) animatedEditable(subject) else editable(subject)

    suspend fun animatedEditor(item: MediaTile): Boolean = animatedEditor(EditSubject.Library(item))

    suspend fun animatedEditor(subject: EditSubject): Boolean {
        if (subject.kind != MediaKind.IMAGE || !animated.supports(subject.mimeType)) return false
        return answer(opens, subject) {
            try { animated.opens(subject) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) { null }
            catch (_: SecurityException) { null }
            catch (_: IllegalArgumentException) { null }
        } ?: false
    }

    suspend fun animatedEditable(item: MediaTile): Boolean = animatedEditable(EditSubject.Library(item))

    suspend fun animatedEditable(subject: EditSubject): Boolean {
        if (!animatedEditor(subject)) return false
        return answer(known, subject) {
            try {
                animated.probe(subject).fold({ failure -> when (failure) {
                    AnimatedFailure.UNREADABLE, AnimatedFailure.NO_MEMORY -> null
                    else -> false
                } }, { true })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) { null }
            catch (_: SecurityException) { null }
            catch (_: IllegalArgumentException) { null }
        } ?: false
    }

    private suspend fun answer(cache: LinkedHashMap<Version, Boolean>, subject: EditSubject, compute: suspend () -> Boolean?): Boolean? {
        val version = when (subject) {
            is EditSubject.Library -> Version(subject.tile.key, subject.tile.generationModified, subject.tile.size)
            is EditSubject.Imported -> Version(subject.path, subject.modifiedMillis, subject.size)
        }
        synchronized(cache) { cache[version] }?.let { return it }
        val answer = compute() ?: return null
        synchronized(cache) { cache[version] = answer }
        return answer
    }

    private fun remembered() = object : LinkedHashMap<Version, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Version, Boolean>) = size > REMEMBERED
    }

    private companion object {
        const val REMEMBERED = 64
    }
}
