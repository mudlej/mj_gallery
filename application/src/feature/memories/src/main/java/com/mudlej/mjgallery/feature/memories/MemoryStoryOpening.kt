package com.mudlej.mjgallery.feature.memories

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class MemoryStoryLaunch(
    val cohort: MemoryCohort,
    val today: LocalDate,
    val resume: MediaTile?,
    val resumePositionMillis: Long,
    val handoffId: String?,
    val plainDay: Boolean = false,
) {
    fun toExtras(): Bundle = Bundle().apply {
        putString(STORY_COHORT, cohort.id)
        putString(STORY_ZONE, cohort.timeZoneId)
        putLong(STORY_TODAY, today.toEpochDay())
        putString(STORY_HANDOFF, handoffId)
        putBoolean(STORY_PLAIN_DAY, plainDay)
        if (resume != null) {
            putString(STORY_RESUME_VOLUME, resume.key.volumeName)
            putString(STORY_RESUME_KIND, resume.key.kind.name)
            putLong(STORY_RESUME_ID, resume.key.mediaStoreId)
            putLong(STORY_RESUME_INSTANT, resume.timelineInstant)
            putLong(STORY_RESUME_ADDED, resume.dateAdded)
            putLong(STORY_RESUME_POSITION, resumePositionMillis)
        }
    }
}

internal const val STORY_COHORT = "memories.story.cohort"
internal const val STORY_ZONE = "memories.story.zone"
internal const val STORY_TODAY = "memories.story.today"
internal const val STORY_HANDOFF = "memories.story.handoff"
internal const val STORY_PLAIN_DAY = "memories.story.plain"
internal const val STORY_RESUME_VOLUME = "memories.story.resume.volume"
internal const val STORY_RESUME_KIND = "memories.story.resume.kind"
internal const val STORY_RESUME_ID = "memories.story.resume.id"
internal const val STORY_RESUME_INSTANT = "memories.story.resume.instant"
internal const val STORY_RESUME_ADDED = "memories.story.resume.added"
internal const val STORY_RESUME_POSITION = "memories.story.resume.position"

internal fun SavedStateHandle.storyStart(prefix: String): StoryStart? {
    val volume = get<String>("$prefix.volume") ?: return null
    val kind = get<String>("$prefix.kind")?.let { name -> MediaKind.entries.firstOrNull { it.name == name } } ?: return null
    val id = get<Long>("$prefix.id") ?: return null
    val key = MediaKey.create(volume, kind, id).getOrNull() ?: return null
    val instant = (get<Long>("$prefix.instant") ?: 0L).coerceAtLeast(0L)
    val added = (get<Long>("$prefix.added") ?: 0L).coerceAtLeast(0L)
    return StoryStart(TimelinePosition(instant, added, key), (get<Long>("$prefix.position") ?: 0L).coerceAtLeast(0L))
}

internal fun SavedStateHandle.setStoryStart(prefix: String, item: MediaTile, positionMillis: Long) {
    set("$prefix.volume", item.key.volumeName)
    set("$prefix.kind", item.key.kind.name)
    set("$prefix.id", item.key.mediaStoreId)
    set("$prefix.instant", item.timelineInstant)
    set("$prefix.added", item.dateAdded)
    set("$prefix.position", positionMillis)
}

@HiltViewModel
class MemoryStoryOpeningViewModel @Inject constructor(private val images: PreviewLoader) : ViewModel() {
    private val mutableLaunch = MutableStateFlow<MemoryStoryLaunch?>(null)
    val launch = mutableLaunch.asStateFlow()
    private var work: Job? = null
    private var open = false
    private var started = false

    fun open(card: MemoryCard, today: LocalDate, width: Int, height: Int): Boolean {
        if (open) return false
        open = true
        val first = card.resume?.media ?: card.start
        val pending = MemoryStoryLaunch(card.cohort, today, card.resume?.media, card.resume?.positionMillis ?: 0L, null)
        if (width <= 0 || height <= 0) {
            mutableLaunch.value = pending
            return true
        }
        val cached = images.cached(first, width, height)?.takeIf { it.matches(first) }
        if (cached != null) {
            mutableLaunch.value = pending.copy(handoffId = images.offerOpening(cached))
            return true
        }
        work = viewModelScope.launch {
            val frame = withTimeoutOrNull(PREPARE_LIMIT_MILLIS) { images.prepare(first, width, height).getOrNull() }
            mutableLaunch.value = pending.copy(handoffId = frame?.takeIf { it.matches(first) }?.let(images::offerOpening))
        }
        return true
    }

    fun launched() {
        mutableLaunch.value = null
        started = true
    }

    fun abandoned(): Boolean {
        if (!open || started) return false
        finished()
        return true
    }

    fun finished() {
        work?.cancel()
        work = null
        mutableLaunch.value?.let { images.discardOpening(it.handoffId) }
        mutableLaunch.value = null
        open = false
        started = false
    }

    override fun onCleared() = finished()

    private companion object {
        const val PREPARE_LIMIT_MILLIS = 300L
    }
}
