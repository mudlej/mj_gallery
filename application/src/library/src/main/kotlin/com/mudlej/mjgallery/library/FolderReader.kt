package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.PagingSource
import androidx.paging.PagingState
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.FolderChildRow
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Singleton
class RoomFolderReader @Inject internal constructor(
    private val database: LibraryDatabase,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : FolderReader {
    override suspend fun open(query: FolderQuery, target: FolderTarget?): Either<FolderReaderFailure, FolderGeneration> =
        withContext(ioDispatcher) {
            try {
                val snapshot = database.albumDao().presentationSnapshot()
                    ?.takeIf { it.phase == AccessPhase.READY && it.albumMetadataReady }
                    ?: return@withContext FolderReaderFailure.NOT_READY.left()
                var folder = query.folder
                while (folder != null && database.folderDao().descendantCount(
                        snapshot.presentationRevision, folder.volumeName, folder.relativePath,
                    ) == 0
                ) {
                    folder = folder.parent
                    currentCoroutineContext().ensureActive()
                }
                val resolvedQuery = query.copy(folder = folder)
                val listing = FolderListing(database, snapshot, resolvedQuery)
                listing.prepare()
                val ordinal = listing.resolve(target.takeIf { resolvedQuery == query })
                val offset = albumCatalogPageStart(ordinal)
                val seed = listing.page(offset, DEEP_TIMELINE_PAGE_SIZE)
                val resolved = seed.firstOrNull { it.globalOrdinal == ordinal }
                if (!listing.isCurrent() || (resolved == null) != (listing.count == 0) ||
                    seed.size != minOf(DEEP_TIMELINE_PAGE_SIZE, listing.count - offset)) {
                    return@withContext FolderReaderFailure.STALE_GENERATION.left()
                }
                FolderGeneration(
                    resolvedQuery, snapshot.presentationRevision, listing.count, resolved, seed,
                    albumPagingFlow(database, ioDispatcher, offset) {
                        FolderPagingSource(listing, seed, ioDispatcher)
                    },
                ).right()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SQLiteException) {
                val typed = failure.toTimelineReaderFailure() ?: throw failure
                FolderReaderFailure.valueOf(typed.name).left()
            }
        }
}

internal class FolderListing(
    private val database: LibraryDatabase,
    val snapshot: TimelinePresentationSnapshot,
    private val query: FolderQuery,
) {
    private val folders = database.folderDao()
    private val albums = database.albumDao()
    private val zone = ZoneId.of(query.timeZoneId)
    private var sections = emptyList<FolderSection>()
    var count: Int = 0
        private set

    suspend fun prepare() {
        val parent = query.folder?.relativePath.orEmpty()
        val volume = query.folder?.volumeName
        val children = folders.children(snapshot.presentationRevision, volume, parent)
        val direct = folders.directCounts(snapshot.presentationRevision, volume, parent).associate { it.volumeName to it.itemCount }
        val collator = Collator.getInstance(Locale.forLanguageTag(query.localeTag))
        val order = Comparator<FolderChildRow> { a, b ->
            val byName = collator.compare(FolderId(a.volumeName, a.relativePath).name, FolderId(b.volumeName, b.relativePath).name)
            if (byName != 0) byName else a.relativePath.compareTo(b.relativePath)
        }
        val grouped = children.groupBy { it.volumeName }
        val volumes = (grouped.keys + direct.keys).sortedWith(compareBy<String> { it != "external_primary" }.thenBy { it })
        count = 0
        sections = volumes.map { name ->
            currentCoroutineContext().ensureActive()
            val section = FolderSection(name, parent, grouped[name].orEmpty().sortedWith(order),
                direct[name] ?: 0, count, query.folder == null)
            count = Math.addExact(count, section.size)
            section
        }
    }

    suspend fun isCurrent(): Boolean = albums.presentationSnapshot().matchesAlbum(snapshot)

    suspend fun resolve(target: FolderTarget?): Int {
        if (count == 0 || target == null) return 0
        for (section in sections) {
            if (section.header && target.stableKey == FolderEntry.Volume(section.volume).stableKey) return section.start
            val child = section.children.indexOfFirst { FolderId(it.volumeName, it.relativePath).stableKey == target.stableKey }
            if (child >= 0) return section.start + (if (section.header) 1 else 0) + child
            val position = target.mediaPosition ?: continue
            if (position.key.volumeName != section.volume || section.directCount == 0) continue
            val exact = folders.directExact(snapshot.presentationRevision, section.volume, section.path,
                position.key.kind, position.key.mediaStoreId)
            val replacement = exact ?: folders.directAfter(snapshot.presentationRevision, section.volume, section.path,
                descendingTimelineComponent(position.timelineInstant), descendingTimelineComponent(position.dateAdded),
                position.key.kind, descendingTimelineComponent(position.key.mediaStoreId), 1).firstOrNull()
                ?: folders.directBefore(snapshot.presentationRevision, section.volume, section.path,
                    descendingTimelineComponent(position.timelineInstant), descendingTimelineComponent(position.dateAdded),
                    position.key.kind, descendingTimelineComponent(position.key.mediaStoreId), 1).firstOrNull()
            if (replacement != null) {
                val resolved = replacement.position()
                return section.mediaStart + folders.directCountBefore(snapshot.presentationRevision, section.volume, section.path,
                    descendingTimelineComponent(resolved.timelineInstant), descendingTimelineComponent(resolved.dateAdded),
                    resolved.key.kind, descendingTimelineComponent(resolved.key.mediaStoreId))
            }
        }
        return target.fallbackOrdinal.coerceAtMost(count - 1)
    }

    suspend fun page(offset: Int, size: Int): List<FolderPageItem> {
        val end = minOf(count, offset + size.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE))
        val result = ArrayList<FolderPageItem>(end - offset)
        fun add(entry: FolderEntry, ordinal: Int) {
            result += FolderPageItem(entry, ordinal, snapshot.presentationRevision)
        }
        for (section in sections) {
            if (section.start >= end || section.start + section.size <= offset) continue
            if (section.header && section.start >= offset) add(FolderEntry.Volume(section.volume), section.start)
            val childStart = section.start + if (section.header) 1 else 0
            for (index in maxOf(0, offset - childStart) until minOf(section.children.size, end - childStart)) {
                currentCoroutineContext().ensureActive()
                val child = section.children[index]
                val cover = folders.cover(snapshot.presentationRevision, child.volumeName, child.relativePath)
                    ?: return emptyList()
                add(FolderEntry.Directory(FolderId(child.volumeName, child.relativePath), child.itemCount, cover.media()), childStart + index)
            }
            val mediaOffset = maxOf(0, offset - section.mediaStart)
            val mediaEnd = minOf(section.directCount, end - section.mediaStart)
            if (mediaEnd <= mediaOffset) continue
            val contextOffset = (mediaOffset - 1).coerceAtLeast(0)
            val rows = folders.directPage(snapshot.presentationRevision, section.volume, section.path,
                mediaEnd - contextOffset, contextOffset)
            var previousDay: Long? = null
            rows.forEachIndexed { index, row ->
                val ordinal = contextOffset + index
                val day = Instant.ofEpochMilli(row.timelineInstant).atZone(zone).toLocalDate().toEpochDay()
                if (ordinal >= mediaOffset) {
                    add(FolderEntry.Media(TimelinePageItem(row.media(), row.position(), ordinal,
                        snapshot.presentationRevision, day, previousDay != day), section.directCount), section.mediaStart + ordinal)
                }
                previousDay = day
            }
        }
        return result
    }
}

private data class FolderSection(
    val volume: String,
    val path: String,
    val children: List<FolderChildRow>,
    val directCount: Int,
    val start: Int,
    val header: Boolean,
) {
    val mediaStart = start + children.size + if (header) 1 else 0
    val size = children.size + directCount + if (header) 1 else 0
}

internal class FolderPagingSource(
    private val listing: FolderListing,
    private val seed: List<FolderPageItem>,
    private val dispatcher: CoroutineDispatcher,
) : PagingSource<Int, FolderPageItem>() {
    override fun getRefreshKey(state: PagingState<Int, FolderPageItem>): Int? =
        state.anchorPosition?.let(state::closestItemToPosition)?.globalOrdinal?.let(::albumCatalogPageStart)

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, FolderPageItem> = withContext(dispatcher) {
        try {
            if (!listing.isCurrent()) return@withContext LoadResult.Invalid()
            val offset = (params.key ?: 0).coerceIn(0, listing.count)
            val size = minOf(params.loadSize, DEEP_TIMELINE_PAGE_SIZE, listing.count - offset)
            val values = if (seed.firstOrNull()?.globalOrdinal == offset && seed.size == size) seed else listing.page(offset, size)
            if (values.size != size || !listing.isCurrent()) return@withContext LoadResult.Invalid()
            LoadResult.Page(values, (offset - DEEP_TIMELINE_PAGE_SIZE).coerceAtLeast(0).takeIf { offset > 0 },
                (offset + size).takeIf { it < listing.count }, offset, listing.count - offset - size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            if (failure.toTimelineReaderFailure() == null) throw failure
            LoadResult.Error(failure)
        }
    }
}
