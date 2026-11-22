package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MEMORY_DAY_REACH
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.memoryCohorts
import com.mudlej.mjgallery.domain.memories.memoryDayCandidates
import com.mudlej.mjgallery.domain.memories.onDay
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MemoryProgressEntity
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest

data class MemoryResume(val key: MediaKey, val ordinal: Int, val positionMillis: Long, val media: MediaTile)

data class MemoryCard(
    val cohort: MemoryCohort,
    val count: Int,
    val cover: MediaTile,
    val start: MediaTile,
    val seen: Boolean,
    val resume: MemoryResume?,
) {
    init {
        require(count > 0)
    }
}

data class MemoryStoryWindow(
    val before: List<MediaTile>,
    val current: MediaTile?,
    val after: List<MediaTile>,
    val ordinal: Int,
    val count: Int,
    val revision: Long,
    val members: MemoryStoryMembers? = null,
)

data class MemoryStoryMembers(val keys: List<MediaKey>)

data class MemoryNeighbourDays(val earlier: LocalDate?, val later: LocalDate?)

interface MemoriesReader {
    fun observeCards(today: LocalDate, zone: ZoneId): Flow<Either<TimelineReaderFailure, List<MemoryCard>>>

    fun observeStory(
        cohort: MemoryCohort,
        anchor: TimelinePosition?,
        members: MemoryStoryMembers? = null,
    ): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>>

    suspend fun neighbourDays(cohort: MemoryCohort): Either<TimelineReaderFailure, MemoryNeighbourDays>
}

private const val STORY_SIDE_LIMIT = 12

internal data class MemorySortSpan(val afterSort: Long, val throughSort: Long)

internal fun MemoryCohort.sortSpan(): MemorySortSpan? = sortSpan(instantRange().startMillis, instantRange().endMillisExclusive)

internal fun MemoryCohort.reachSpan(): MemorySortSpan? = sortSpan(
    onDay(targetEpochDay - MEMORY_DAY_REACH).instantRange().startMillis,
    onDay(targetEpochDay + MEMORY_DAY_REACH).instantRange().endMillisExclusive,
)

private fun sortSpan(startMillis: Long, endMillisExclusive: Long): MemorySortSpan? {
    val start = startMillis.coerceAtLeast(0L)
    if (endMillisExclusive <= start) return null
    return MemorySortSpan(descendingTimelineComponent(endMillisExclusive), descendingTimelineComponent(start))
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class RoomMemoriesReader @Inject constructor(private val database: LibraryDatabase) : MemoriesReader {
    private val dao get() = database.memoryDao()

    override fun observeCards(today: LocalDate, zone: ZoneId) =
        database.invalidationTracker.createFlow(*STORY_TABLES, "memory_progress", "memory_seen_item")
            .mapLatest { fenced { revision, itemCount -> cards(today, zone, revision, itemCount) } }.distinctUntilChanged()

    override fun observeStory(cohort: MemoryCohort, anchor: TimelinePosition?, members: MemoryStoryMembers?) = flow {
        var fixed = members
        emitAll(storyChanges().mapLatest { fenced { revision, _ -> story(cohort, anchor, fixed, revision) }.also { read -> read.getOrNull()?.let { fixed = it.members } } })
    }.distinctUntilChanged()

    override suspend fun neighbourDays(cohort: MemoryCohort) = fenced { revision, itemCount ->
        val span = cohort.sortSpan()?.takeIf { itemCount > 0 }
        MemoryNeighbourDays(
            earlier = span?.let { dao.earlierInstant(revision, it.throughSort) }?.let(::captureDay),
            later = span?.let { dao.laterInstant(revision, it.afterSort) }?.let(::captureDay),
        )
    }

    internal fun storyChanges() = database.invalidationTracker.createFlow(*STORY_TABLES)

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
        val earliestYear = Instant.ofEpochMilli(oldest.timelineInstant).atZone(LOCAL_CAPTURE_ZONE).year
        val progress = dao.progress(today.toEpochDay()).associateBy(MemoryProgressEntity::cohortId)
        return memoryCohorts(today, earliestYear, zone.id).mapNotNull { milestone ->
            val reach = milestone.reachSpan() ?: return@mapNotNull null
            val counts = dao.dayCounts(revision, reach.afterSort, reach.throughSort).associate { it.epochDay to it.count }
            val day = memoryDayCandidates(milestone.targetEpochDay).firstOrNull { (counts[it] ?: 0) > 0 } ?: return@mapNotNull null
            val cohort = milestone.onDay(day)
            val span = cohort.sortSpan() ?: return@mapNotNull null
            card(cohort, span, counts.getValue(day), revision, progress[cohort.id])
        }
    }

    private suspend fun card(
        cohort: MemoryCohort,
        span: MemorySortSpan,
        count: Int,
        revision: Long,
        progress: MemoryProgressEntity?,
    ): MemoryCard? {
        val camera = dao.firstCameraRow(revision, span.afterSort, span.throughSort)
        val start = if (camera != null && count == 1) camera
            else dao.playRows(revision, span.afterSort, span.throughSort, 1, 0).firstOrNull() ?: return null
        val resume = progress?.resumeKey()?.let { key ->
            dao.member(revision, span.afterSort, span.throughSort, key.volumeName, key.kind, key.mediaStoreId)?.let { row ->
                MemoryResume(key, countBefore(revision, span, row.position()), progress.resumePositionMillis, row.media())
            }
        }
        val seen = progress?.completed == true && !dao.hasUnseen(revision, span.afterSort, span.throughSort, cohort.id)
        val startTile = start.media()
        return MemoryCard(cohort, count, camera?.media() ?: startTile, startTile, seen, resume)
    }

    private suspend fun story(cohort: MemoryCohort, anchor: TimelinePosition?, fixed: MemoryStoryMembers?, revision: Long): MemoryStoryWindow {
        val members = fixed ?: MemoryStoryMembers(cohort.sortSpan()?.let { span ->
            dao.playKeys(revision, span.afterSort, span.throughSort).map { persistedMediaKey(it.volumeName, it.kind, it.mediaStoreId) }
        }.orEmpty())
        val keys = members.keys
        val present = present(cohort, revision, keys)
        val at = if (anchor == null) keys.indexOfFirst(present::contains) else keys.indexOf(anchor.key)
        if (at < 0) {
            val after = tiles(revision, keys.asSequence().filter(present::contains).take(STORY_SIDE_LIMIT).toList())
            return MemoryStoryWindow(emptyList(), null, after, 0, present.size, revision, members)
        }
        val earlier = keys.subList(0, at).filter(present::contains)
        val before = tiles(revision, earlier.takeLast(STORY_SIDE_LIMIT))
        val current = keys[at].takeIf(present::contains)?.let { tiles(revision, listOf(it)).firstOrNull() }
        val after = tiles(revision, keys.subList(at + 1, keys.size).asSequence().filter(present::contains).take(STORY_SIDE_LIMIT).toList())
        return MemoryStoryWindow(before, current, after, earlier.size, present.size, revision, members)
    }

    private suspend fun present(cohort: MemoryCohort, revision: Long, keys: List<MediaKey>): Set<MediaKey> {
        val onDay = cohort.sortSpan()?.let { span ->
            dao.dayKeys(revision, span.afterSort, span.throughSort).mapTo(HashSet()) { persistedMediaKey(it.volumeName, it.kind, it.mediaStoreId) }
        }.orEmpty()
        return keys.filterTo(HashSet()) { it in onDay || tiles(revision, listOf(it)).isNotEmpty() }
    }

    private suspend fun tiles(revision: Long, keys: List<MediaKey>): List<MediaTile> = keys.mapNotNull { key ->
        database.timelineDao().activeRow(revision, key.volumeName, key.kind, key.mediaStoreId)?.media()
    }

    private suspend fun countBefore(revision: Long, span: MemorySortSpan, position: TimelinePosition): Int = dao.countBefore(
        revision, span.throughSort, descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.volumeName, position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
    )
}

private fun captureDay(timelineInstant: Long): LocalDate = Instant.ofEpochMilli(timelineInstant).atZone(LOCAL_CAPTURE_ZONE).toLocalDate()

private val STORY_TABLES = arrayOf("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint", *MEMORY_SOURCE_TABLES)

private fun MemoryProgressEntity.resumeKey(): MediaKey? {
    val volume = resumeVolumeName ?: return null
    val kind = resumeKind ?: return null
    val id = resumeMediaStoreId ?: return null
    return MediaKey.create(volume, kind, id).getOrNull()
}
