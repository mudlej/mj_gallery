package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EditorEligibility @Inject constructor(private val animated: AnimatedEditEngine) {
    private data class Version(val key: MediaKey, val generation: Long, val size: Long)

    private val known = object : LinkedHashMap<Version, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Version, Boolean>) = size > REMEMBERED
    }

    suspend fun canEdit(item: MediaTile): Boolean = editable(item) || animatedEditable(item)

    fun animatedEditor(item: MediaTile): Boolean = item.key.kind == MediaKind.IMAGE && animated.supports(item.mimeType)

    suspend fun animatedEditable(item: MediaTile): Boolean {
        if (!animatedEditor(item)) return false
        val version = Version(item.key, item.generationModified, item.size)
        synchronized(known) { known[version] }?.let { return it }
        val answer = animated.probe(item).isRight()
        synchronized(known) { known[version] = answer }
        return answer
    }

    private companion object {
        const val REMEMBERED = 64
    }
}
