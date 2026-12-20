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
import com.mudlej.mjgallery.library.FavoritesStoryReader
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

sealed interface MemoryStorySource {
    data class Cohort(val cohort: MemoryCohort) : MemoryStorySource

    data object Favorites : MemoryStorySource
}

data class MemoryStoryLaunch(
    val source: MemoryStorySource,
    val today: LocalDate,
    val resume: MediaTile?,
    val resumePositionMillis: Long,
    val handoffId: String?,
    val plainDay: Boolean = false,
) {
    constructor(
        cohort: MemoryCohort,
        today: LocalDate,
        resume: MediaTile?,
        resumePositionMillis: Long,
        handoffId: String?,
        plainDay: Boolean = false,
    ) : this(MemoryStorySource.Cohort(cohort), today, resume, resumePositionMillis, handoffId, plainDay)

    val cohort: MemoryCohort? get() = (source as? MemoryStorySource.Cohort)?.cohort

    fun toExtras(): Bundle = Bundle().apply {
        savedState().forEach { (key, value) ->
            when (value) {
                is Long -> putLong(key, value)
                is Boolean -> putBoolean(key, value)
                else -> putString(key, value as String?)
            }
        }
    }

    internal fun savedState(): Map<String, Any?> = buildMap {
        when (source) {
            is MemoryStorySource.Cohort -> {
                put(STORY_COHORT, source.cohort.id)
                put(STORY_ZONE, source.cohort.timeZoneId)
            }
            MemoryStorySource.Favorites -> put(STORY_SOURCE, STORY_SOURCE_FAVORITES)
        }
        put(STORY_TODAY, today.toEpochDay())
        put(STORY_HANDOFF, handoffId)
        put(STORY_PLAIN_DAY, plainDay)
        if (resume != null) {
            put(STORY_RESUME_VOLUME, resume.key.volumeName)
            put(STORY_RESUME_KIND, resume.key.kind.name)
            put(STORY_RESUME_ID, resume.key.mediaStoreId)
            put(STORY_RESUME_INSTANT, resume.timelineInstant)
            put(STORY_RESUME_ADDED, resume.dateAdded)
            put(STORY_RESUME_POSITION, resumePositionMillis)
        }
    }
}

internal const val STORY_SOURCE = "memories.story.source"
internal const val STORY_SOURCE_FAVORITES = "favorites"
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

internal fun SavedStateHandle.storySource(): MemoryStorySource? =
    if (get<String>(STORY_SOURCE) == STORY_SOURCE_FAVORITES) {
        MemoryStorySource.Favorites
    } else {
        get<String>(STORY_COHORT)?.let { id -> get<String>(STORY_ZONE)?.let { zone -> MemoryCohort.parse(id, zone) } }
            ?.let(MemoryStorySource::Cohort)
    }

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
class MemoryStoryOpeningViewModel @Inject constructor(
    private val images: PreviewLoader,
    private val favorites: FavoritesStoryReader,
) : ViewModel() {
    private val mutableLaunch = MutableStateFlow<MemoryStoryLaunch?>(null)
    val launch = mutableLaunch.asStateFlow()
    private var work: Job? = null
    private var handoffId: String? = null
    private var open = false
    private var started = false

    fun open(card: MemoryCard, today: LocalDate, width: Int, height: Int): Boolean {
        if (open) return false
        open = true
        handoffId = null
        val first = card.resume?.media ?: card.start
        val pending = MemoryStoryLaunch(card.cohort, today, card.resume?.media, card.resume?.positionMillis ?: 0L, null)
        if (width <= 0 || height <= 0) {
            mutableLaunch.value = pending
            return true
        }
        val cached = images.cached(first, width, height)?.takeIf { it.matches(first) }
        if (cached != null) {
            val offered = images.offerOpening(cached)
            handoffId = offered
            mutableLaunch.value = pending.copy(handoffId = offered)
            return true
        }
        work = viewModelScope.launch {
            val frame = withTimeoutOrNull(PREPARE_LIMIT_MILLIS) { images.prepare(first, width, height).getOrNull() }
            val offered = frame?.takeIf { it.matches(first) }?.let(images::offerOpening)
            handoffId = offered
            mutableLaunch.value = pending.copy(handoffId = offered)
        }
        return true
    }

    fun openFavorites(today: LocalDate, width: Int, height: Int): Boolean {
        if (open) return false
        open = true
        handoffId = null
        val pending = MemoryStoryLaunch(MemoryStorySource.Favorites, today, null, 0L, null)
        work = viewModelScope.launch {
            val frame = if (width <= 0 || height <= 0) null else withTimeoutOrNull(PREPARE_LIMIT_MILLIS) {
                val first = favorites.first().getOrNull() ?: return@withTimeoutOrNull null
                images.cached(first, width, height)?.takeIf { it.matches(first) }
                    ?: images.prepare(first, width, height).getOrNull()?.takeIf { it.matches(first) }
            }
            val offered = frame?.let(images::offerOpening)
            handoffId = offered
            mutableLaunch.value = pending.copy(handoffId = offered)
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
        images.discardOpening(handoffId ?: mutableLaunch.value?.handoffId)
        handoffId = null
        mutableLaunch.value = null
        open = false
        started = false
    }

    override fun onCleared() = finished()

    private companion object {
        const val PREPARE_LIMIT_MILLIS = 300L
    }
}
