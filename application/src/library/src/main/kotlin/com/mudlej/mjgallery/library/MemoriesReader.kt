package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.memoryCohorts
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MemoryProgressEntity
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest

data class MemoryResume(val key: MediaKey, val ordinal: Int, val positionMillis: Long, val media: MediaTile)

data class MemoryCard(
    val cohort: MemoryCohort,
    val count: Int,
    val covers: List<MediaTile>,
    val seen: Boolean,
    val resume: MemoryResume?,
) {
    init {
        require(count > 0)
        require(covers.size in 1..MEMORY_COVER_LIMIT)
    }
}

data class MemoryStoryWindow(
    val before: List<MediaTile>,
    val current: MediaTile?,
    val after: List<MediaTile>,
    val ordinal: Int,
    val count: Int,
    val revision: Long,
)

interface MemoriesReader {
    fun observeCards(today: LocalDate, zone: ZoneId): Flow<Either<TimelineReaderFailure, List<MemoryCard>>>
    fun observeStory(cohort: MemoryCohort, anchor: TimelinePosition?): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>>
}

internal const val MEMORY_COVER_LIMIT = 4
private const val STORY_SIDE_LIMIT = 12

internal data class MemorySortSpan(val afterSort: Long, val throughSort: Long)

internal fun MemoryCohort.sortSpan(): MemorySortSpan? {
    val range = instantRange()
    val start = range.startMillis.coerceAtLeast(0L)
    if (range.endMillisExclusive <= start) return null
    return MemorySortSpan(descendingTimelineComponent(range.endMillisExclusive), descendingTimelineComponent(start))
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class RoomMemoriesReader @Inject constructor(private val database: LibraryDatabase) : MemoriesReader {
    private val dao get() = database.memoryDao()

    override fun observeCards(today: LocalDate, zone: ZoneId) =
        changes().mapLatest { fenced { revision, itemCount -> cards(today, zone, revision, itemCount) } }.distinctUntilChanged()

    override fun observeStory(cohort: MemoryCohort, anchor: TimelinePosition?) =
        changes().mapLatest { fenced { revision, _ -> story(cohort, anchor, revision) } }.distinctUntilChanged()

    private fun changes() = database.invalidationTracker.createFlow(
        "media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint", "memory_progress", "memory_seen_item",
    )

    private suspend fun <T> fenced(read: suspend (revision: Long, itemCount: Int) -> T): Either<TimelineReaderFailure, T> = try {
        val timeline = database.timelineDao()
        val snapshot = timeline.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val result = read(snapshot.presentationRevision, snapshot.itemCount)
            if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left() else result.right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }

    private suspend fun cards(today: LocalDate, zone: ZoneId, revision: Long, itemCount: Int): List<MemoryCard> {
        val oldest = (if (itemCount == 0) null else database.timelineDao().oldestRows(revision, 1).firstOrNull()) ?: return emptyList()
        val earliestYear = Instant.ofEpochMilli(oldest.timelineInstant).atZone(zone).year
        val progress = dao.progress(today.toEpochDay(), zone.id).associateBy(MemoryProgressEntity::cohortId)
        return memoryCohorts(today, earliestYear, zone.id).mapNotNull { card(it, revision, progress[it.id]) }
    }

    private suspend fun card(cohort: MemoryCohort, revision: Long, progress: MemoryProgressEntity?): MemoryCard? {
        val span = cohort.sortSpan() ?: return null
        val count = dao.count(revision, span.afterSort, span.throughSort)
        if (count == 0) return null
        val covers = if (count <= MEMORY_COVER_LIMIT) {
            dao.playRows(revision, span.afterSort, span.throughSort, MEMORY_COVER_LIMIT, 0)
        } else {
            listOf(0, (count - 1) / 3, 2 * (count - 1) / 3).flatMap { dao.playRows(revision, span.afterSort, span.throughSort, 1, it) } +
                dao.newestRows(revision, span.afterSort, span.throughSort, 1)
        }
        if (covers.isEmpty()) return null
        val resume = progress?.resumeKey()?.let { key ->
            dao.member(revision, span.afterSort, span.throughSort, key.volumeName, key.kind, key.mediaStoreId)?.let { row ->
                MemoryResume(key, countBefore(revision, span, row.position()), progress.resumePositionMillis, row.media())
            }
        }
        val seen = progress?.completed == true && !dao.hasUnseen(revision, span.afterSort, span.throughSort, cohort.id)
        return MemoryCard(cohort, count, covers.map(TimelinePageRow::media), seen, resume)
    }

    private suspend fun story(cohort: MemoryCohort, anchor: TimelinePosition?, revision: Long): MemoryStoryWindow {
        val span = cohort.sortSpan() ?: return MemoryStoryWindow(emptyList(), null, emptyList(), 0, 0, revision)
        val count = dao.count(revision, span.afterSort, span.throughSort)
        val row = if (anchor == null) {
            dao.playRows(revision, span.afterSort, span.throughSort, 1, 0).firstOrNull()
        } else {
            dao.member(revision, span.afterSort, span.throughSort, anchor.key.volumeName, anchor.key.kind, anchor.key.mediaStoreId)
        }
        val position = row?.position() ?: anchor ?: return MemoryStoryWindow(emptyList(), null, emptyList(), 0, count, revision)
        val instant = descendingTimelineComponent(position.timelineInstant)
        return when {
            instant <= span.afterSort -> MemoryStoryWindow(
                before = dao.newestRows(revision, span.afterSort, span.throughSort, STORY_SIDE_LIMIT).asReversed().map(TimelinePageRow::media),
                current = null, after = emptyList(), ordinal = count, count = count, revision = revision,
            )
            instant > span.throughSort -> MemoryStoryWindow(
                before = emptyList(), current = null,
                after = dao.playRows(revision, span.afterSort, span.throughSort, STORY_SIDE_LIMIT, 0).map(TimelinePageRow::media),
                ordinal = 0, count = count, revision = revision,
            )
            else -> {
                val added = descendingTimelineComponent(position.dateAdded)
                val id = descendingTimelineComponent(position.key.mediaStoreId)
                MemoryStoryWindow(
                    before = dao.rowsBefore(revision, span.throughSort, instant, added, position.key.volumeName, position.key.kind, id,
                        STORY_SIDE_LIMIT).asReversed().map(TimelinePageRow::media),
                    current = row?.media(),
                    after = dao.rowsAfter(revision, span.afterSort, instant, added, position.key.volumeName, position.key.kind, id,
                        STORY_SIDE_LIMIT).map(TimelinePageRow::media),
                    ordinal = countBefore(revision, span, position),
                    count = count,
                    revision = revision,
                )
            }
        }
    }

    private suspend fun countBefore(revision: Long, span: MemorySortSpan, position: TimelinePosition): Int = dao.countBefore(
        revision, span.throughSort, descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.volumeName, position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
    )
}

private fun MemoryProgressEntity.resumeKey(): MediaKey? {
    val volume = resumeVolumeName ?: return null
    val kind = resumeKind ?: return null
    val id = resumeMediaStoreId ?: return null
    return MediaKey.create(volume, kind, id).getOrNull()
}
