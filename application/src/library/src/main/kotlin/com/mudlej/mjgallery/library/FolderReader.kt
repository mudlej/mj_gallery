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
import com.mudlej.mjgallery.library.db.FolderChildPageRow
import com.mudlej.mjgallery.library.db.FolderDao
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.currentFolderSortKeyVersion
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
                if (database.folderDao().collectionSortKeyVersion() != currentFolderSortKeyVersion()) {
                    return@withContext FolderReaderFailure.NOT_READY.left()
                }
                var folder = query.folder
                while (folder != null && database.folderDao().descendantCount(
                        snapshot.presentationRevision,
                        folder.volumeName,
                        folder.relativePath,
                    ) == 0
                ) {
                    folder = folder.parent
                    currentCoroutineContext().ensureActive()
                }
                val resolvedQuery = query.copy(folder = folder)
                val listing = FolderListing(database.folderDao(), database.albumDao(), snapshot, resolvedQuery)
                listing.prepare()
                val resolved = listing.resolve(target.takeIf { resolvedQuery == query })
                val seed = resolved?.let { listing.window(it, DEEP_TIMELINE_PAGE_SIZE) }.orEmpty()
                if (!listing.isCurrent() || (resolved == null) != (listing.count == 0) ||
                    seed.size != minOf(DEEP_TIMELINE_PAGE_SIZE, listing.count) ||
                    resolved != null && seed.none { it.entry.stableKey == resolved.entry.stableKey }
                ) return@withContext FolderReaderFailure.STALE_GENERATION.left()
                FolderGeneration(
                    resolvedQuery,
                    snapshot.presentationRevision,
                    listing.count,
                    resolved,
                    seed,
                    albumPagingFlow(database, ioDispatcher, resolved) {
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
    private val folders: FolderDao,
    private val albums: com.mudlej.mjgallery.library.db.AlbumDao,
    val snapshot: TimelinePresentationSnapshot,
    private val query: FolderQuery,
) {
    private val zone = ZoneId.of(query.timeZoneId)
    private val arabic = Locale.forLanguageTag(query.localeTag).language == "ar"
    private val collator = Collator.getInstance(if (arabic) Locale.forLanguageTag("ar") else Locale.ENGLISH)
    private var sections = emptyList<FolderSection>()
    var count: Int = 0
        private set

    suspend fun prepare() {
        val parent = query.folder?.relativePath.orEmpty()
        val root = query.folder == null
        val rows = if (root) {
            folders.rootSections(snapshot.presentationRevision).map {
                Triple(it.volumeName, it.childCount, it.directItemCount)
            }
        } else {
            val folder = requireNotNull(query.folder)
            val node = folders.node(snapshot.presentationRevision, folder.volumeName, folder.relativePath)
                ?: emptyList<FolderSection>().let { sections = it; count = 0; return }
            listOf(Triple(folder.volumeName, folders.childCount(
                snapshot.presentationRevision,
                folder.volumeName,
                folder.relativePath,
            ), node.directItemCount))
        }
        count = 0
        sections = rows.map { (volume, childCount, directCount) ->
            FolderSection(volume, parent, childCount, directCount, count, root).also {
                count = Math.addExact(count, it.size)
            }
        }
    }

    suspend fun isCurrent(): Boolean = albums.presentationSnapshot().matchesAlbum(snapshot)

    suspend fun directoryCovers(limit: Int): List<com.mudlej.mjgallery.domain.media.MediaTile> = buildList {
        for (section in sections) {
            if (size >= limit) break
            if (section.childCount > 0) addAll(childrenStart(section, minOf(limit - size, section.childCount)).map { it.coverMedia() })
        }
    }

    suspend fun resolve(target: FolderTarget?): FolderPageItem? {
        if (count == 0) return null
        if (target == null) return first()
        val volumeTarget = target.volumeName ?: target.stableKey.removePrefix("volume:")
            .takeIf { target.stableKey.startsWith("volume:") }
        sections.firstOrNull { it.header && it.volume == volumeTarget }?.let { section ->
            return FolderPageItem(FolderEntry.Volume(section.volume), section.start, snapshot.presentationRevision)
        }
        val folderTarget = target.folder ?: parseFolderStableKey(target.stableKey)
        if (folderTarget != null) resolveFolder(folderTarget)?.let { return it }
        target.mediaPosition?.let { position -> resolveMedia(position)?.let { return it } }
        return first()
    }

    suspend fun window(anchor: FolderPageItem, size: Int): List<FolderPageItem> {
        val bounded = size.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE)
        var beforeCount = minOf(anchor.globalOrdinal, bounded / 2)
        var afterCount = minOf(count - anchor.globalOrdinal - 1, bounded - beforeCount - 1)
        beforeCount = minOf(anchor.globalOrdinal, bounded - afterCount - 1)
        return normalizeDayStarts(before(anchor, beforeCount) + anchor + after(anchor, afterCount))
    }

    suspend fun startWindow(size: Int): List<FolderPageItem> = if (count == 0) emptyList() else window(first(), size)

    suspend fun after(anchor: FolderPageItem, limit: Int): List<FolderPageItem> {
        if (limit <= 0 || anchor.globalOrdinal >= count - 1) return emptyList()
        val result = ArrayList<FolderPageItem>(limit)
        var sectionIndex = sections.indexOfFirst { anchor.globalOrdinal in it.start until it.start + it.size }
        var current: FolderPageItem? = anchor
        while (result.size < limit && sectionIndex in sections.indices) {
            val section = sections[sectionIndex]
            appendWithinSection(section, current, limit - result.size, result)
            sectionIndex++
            current = null
        }
        return result
    }

    suspend fun before(anchor: FolderPageItem, limit: Int): List<FolderPageItem> {
        if (limit <= 0 || anchor.globalOrdinal == 0) return emptyList()
        val reverse = ArrayList<FolderPageItem>(limit)
        var sectionIndex = sections.indexOfFirst { anchor.globalOrdinal in it.start until it.start + it.size }
        var current: FolderPageItem? = anchor
        while (reverse.size < limit && sectionIndex >= 0) {
            val section = sections[sectionIndex]
            prependWithinSection(section, current, limit - reverse.size, reverse)
            sectionIndex--
            current = null
        }
        return reverse.asReversed()
    }

    private suspend fun first(): FolderPageItem {
        val section = sections.first()
        if (section.header) return volumeItem(section)
        childrenStart(section, 1).firstOrNull()?.let { return childItem(it, section.childStart) }
        return mediaStart(section, 1).single()
    }

    private suspend fun resolveFolder(folder: FolderId): FolderPageItem? {
        val section = sections.firstOrNull { it.volume == folder.volumeName } ?: return null
        if (folder.parent?.relativePath.orEmpty() != section.path) return null
        val row = folders.childExact(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            folder.relativePath,
        ) ?: run {
            val key = collator.getCollationKey(folder.name).toByteArray()
            childrenAfter(section, key, folder.relativePath, 1).firstOrNull()
                ?: childrenBefore(section, key, folder.relativePath, 1).firstOrNull()
        } ?: return null
        val before = childCountBefore(section, row)
        return childItem(row, section.childStart + before)
    }

    private suspend fun resolveMedia(position: TimelinePosition): FolderPageItem? {
        val section = sections.firstOrNull { it.volume == position.key.volumeName && it.directCount > 0 }
            ?: return null
        val row = folders.directExact(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            position.key.kind,
            position.key.mediaStoreId,
        ) ?: folders.directAfter(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded),
            position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId),
            1,
        ).firstOrNull() ?: folders.directBefore(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded),
            position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId),
            1,
        ).firstOrNull() ?: return null
        val resolved = row.position()
        val local = folders.directCountBefore(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            descendingTimelineComponent(resolved.timelineInstant),
            descendingTimelineComponent(resolved.dateAdded),
            resolved.key.kind,
            descendingTimelineComponent(resolved.key.mediaStoreId),
        )
        return mediaItems(section, listOf(row), local, null).single()
    }

    private suspend fun appendWithinSection(
        section: FolderSection,
        anchor: FolderPageItem?,
        limit: Int,
        output: MutableList<FolderPageItem>,
    ) {
        var remaining = limit
        when (val entry = anchor?.entry) {
            is FolderEntry.Media -> {
                val rows = directAfter(section, entry.item.position, remaining)
                output += mediaItems(section, rows, entry.item.globalOrdinal + 1, entry.item.position)
                return
            }
            is FolderEntry.Directory -> {
                val rows = childrenAfter(
                    section,
                    requireNotNull(anchor.folderSortKey),
                    entry.id.relativePath,
                    remaining,
                )
                val local = anchor.globalOrdinal - section.childStart + 1
                output += rows.mapIndexed { index, row -> childItem(row, section.childStart + local + index) }
                remaining -= rows.size
            }
            is FolderEntry.Volume -> Unit
            null -> if (section.header && remaining > 0) {
                output += volumeItem(section)
                remaining--
            }
        }
        if (remaining > 0 && anchor?.entry !is FolderEntry.Directory) {
            val start = childrenStart(section, remaining)
            output += start.mapIndexed { index, row -> childItem(row, section.childStart + index) }
            remaining -= start.size
        }
        if (remaining > 0) output += mediaStart(section, remaining)
    }

    private suspend fun prependWithinSection(
        section: FolderSection,
        anchor: FolderPageItem?,
        limit: Int,
        output: MutableList<FolderPageItem>,
    ) {
        var remaining = limit
        when (val entry = anchor?.entry) {
            is FolderEntry.Media -> {
                val rows = mediaBefore(section, entry, remaining)
                output += rows
                remaining -= rows.size
            }
            is FolderEntry.Directory -> {
                val rows = childrenBefore(
                    section,
                    requireNotNull(anchor.folderSortKey),
                    entry.id.relativePath,
                    remaining,
                )
                val local = anchor.globalOrdinal - section.childStart
                output += rows.mapIndexed { index, row -> childItem(row, section.childStart + local - index - 1) }
                remaining -= rows.size
            }
            is FolderEntry.Volume -> return
            null -> {
                val media = mediaEnd(section, remaining)
                output += media
                remaining -= media.size
            }
        }
        if (remaining > 0 && anchor?.entry !is FolderEntry.Directory) {
            val children = childrenEnd(section, remaining)
            output += children.mapIndexed { index, row ->
                childItem(row, section.childStart + section.childCount - index - 1)
            }
            remaining -= children.size
        }
        if (remaining > 0 && section.header) output += volumeItem(section)
    }

    private fun volumeItem(section: FolderSection) = FolderPageItem(
        FolderEntry.Volume(section.volume),
        section.start,
        snapshot.presentationRevision,
    )

    private fun childItem(row: FolderChildPageRow, ordinal: Int) = FolderPageItem(
        FolderEntry.Directory(
            FolderId(row.volumeName, row.relativePath),
            row.itemCount,
            row.coverMedia(),
        ),
        ordinal,
        snapshot.presentationRevision,
        if (arabic) row.arabicKey else row.englishKey,
    )

    private suspend fun mediaStart(section: FolderSection, limit: Int): List<FolderPageItem> = mediaItems(
        section,
        folders.directStart(snapshot.presentationRevision, section.volume, section.path, minOf(limit, section.directCount)),
        0,
        null,
    )

    private suspend fun mediaEnd(section: FolderSection, limit: Int): List<FolderPageItem> {
        val expected = minOf(limit, section.directCount)
        val rows = folders.directEnd(snapshot.presentationRevision, section.volume, section.path, expected)
        return mediaItems(section, rows.asReversed(), section.directCount - rows.size, null).asReversed()
    }

    private suspend fun mediaBefore(
        section: FolderSection,
        anchor: FolderEntry.Media,
        limit: Int,
    ): List<FolderPageItem> {
        val expected = minOf(limit, anchor.item.globalOrdinal)
        if (expected == 0) return emptyList()
        val needsContext = anchor.item.globalOrdinal > expected
        val rows = folders.directBefore(
            snapshot.presentationRevision,
            section.volume,
            section.path,
            descendingTimelineComponent(anchor.item.position.timelineInstant),
            descendingTimelineComponent(anchor.item.position.dateAdded),
            anchor.item.position.key.kind,
            descendingTimelineComponent(anchor.item.position.key.mediaStoreId),
            expected + if (needsContext) 1 else 0,
        )
        val visible = rows.take(expected).asReversed()
        val context = rows.getOrNull(expected)?.position()
        return mediaItems(section, visible, anchor.item.globalOrdinal - expected, context).asReversed()
    }

    private suspend fun directAfter(
        section: FolderSection,
        position: TimelinePosition,
        limit: Int,
    ) = folders.directAfter(
        snapshot.presentationRevision,
        section.volume,
        section.path,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )

    private fun mediaItems(
        section: FolderSection,
        rows: List<TimelinePageRow>,
        localStart: Int,
        previous: TimelinePosition?,
    ): List<FolderPageItem> {
        var previousDay = previous?.epochDay(zone)
        return rows.mapIndexed { index, row ->
            val local = localStart + index
            val position = row.position()
            val day = position.epochDay(zone)
            val media = FolderEntry.Media(
                TimelinePageItem(
                    row.media(),
                    position,
                    local,
                    snapshot.presentationRevision,
                    day,
                    previousDay != day,
                ),
                section.directCount,
            )
            previousDay = day
            FolderPageItem(media, section.mediaStart + local, snapshot.presentationRevision)
        }
    }

    private fun normalizeDayStarts(items: List<FolderPageItem>): List<FolderPageItem> {
        var previous: Pair<String, Long>? = null
        return items.mapIndexed { index, page ->
            val media = page.entry as? FolderEntry.Media
            if (media == null) {
                previous = null
                page
            } else {
                val current = media.item.media.key.volumeName to media.item.epochDay
                val starts = if (index == 0 || previous == null) media.item.startsEpochDay else previous != current
                previous = current
                page.copy(entry = media.copy(item = media.item.copy(startsEpochDay = starts)))
            }
        }
    }

    private suspend fun childrenStart(section: FolderSection, limit: Int) = if (arabic) {
        folders.childrenArabicStart(snapshot.presentationRevision, section.volume, section.path, limit)
    } else folders.childrenEnglishStart(snapshot.presentationRevision, section.volume, section.path, limit)

    private suspend fun childrenEnd(section: FolderSection, limit: Int) = if (arabic) {
        folders.childrenArabicEnd(snapshot.presentationRevision, section.volume, section.path, limit)
    } else folders.childrenEnglishEnd(snapshot.presentationRevision, section.volume, section.path, limit)

    private suspend fun childrenAfter(
        section: FolderSection,
        key: ByteArray,
        path: String,
        limit: Int,
    ) = if (arabic) folders.childrenArabicAfter(
        snapshot.presentationRevision, section.volume, section.path, key, path, limit,
    ) else folders.childrenEnglishAfter(
        snapshot.presentationRevision, section.volume, section.path, key, path, limit,
    )

    private suspend fun childrenBefore(
        section: FolderSection,
        key: ByteArray,
        path: String,
        limit: Int,
    ) = if (arabic) folders.childrenArabicBefore(
        snapshot.presentationRevision, section.volume, section.path, key, path, limit,
    ) else folders.childrenEnglishBefore(
        snapshot.presentationRevision, section.volume, section.path, key, path, limit,
    )

    private suspend fun childCountBefore(section: FolderSection, row: FolderChildPageRow) = if (arabic) {
        folders.childrenArabicCountBefore(
            snapshot.presentationRevision, section.volume, section.path, row.arabicKey, row.relativePath,
        )
    } else folders.childrenEnglishCountBefore(
        snapshot.presentationRevision, section.volume, section.path, row.englishKey, row.relativePath,
    )
}

private data class FolderSection(
    val volume: String,
    val path: String,
    val childCount: Int,
    val directCount: Int,
    val start: Int,
    val header: Boolean,
) {
    val childStart = start + if (header) 1 else 0
    val mediaStart = childStart + childCount
    val size = childCount + directCount + if (header) 1 else 0
}

internal class FolderPagingSource(
    private val listing: FolderListing,
    private val seed: List<FolderPageItem>,
    private val dispatcher: CoroutineDispatcher,
) : PagingSource<FolderPageItem, FolderPageItem>() {
    override fun getRefreshKey(state: PagingState<FolderPageItem, FolderPageItem>): FolderPageItem? =
        state.anchorPosition?.let(state::closestItemToPosition)

    override suspend fun load(
        params: LoadParams<FolderPageItem>,
    ): LoadResult<FolderPageItem, FolderPageItem> = withContext(dispatcher) {
        try {
            if (!listing.isCurrent()) return@withContext LoadResult.Invalid()
            val size = params.loadSize.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE)
            val values = when (params) {
                is LoadParams.Refresh -> params.key.let { key -> if (key != null && seed.any {
                        it.globalOrdinal == key.globalOrdinal && it.entry.stableKey == key.entry.stableKey
                    } && seed.size == minOf(size, listing.count)
                ) seed else key?.let { listing.window(it, size) } ?: listing.startWindow(size) }
                is LoadParams.Append -> listing.after(params.key, size)
                is LoadParams.Prepend -> listing.before(params.key, size)
            }
            if (!listing.isCurrent()) return@withContext LoadResult.Invalid()
            val first = values.firstOrNull()
            val last = values.lastOrNull()
            LoadResult.Page(
                values,
                first?.takeIf { it.globalOrdinal > 0 },
                last?.takeIf { it.globalOrdinal < listing.count - 1 },
                first?.globalOrdinal ?: 0,
                last?.let { listing.count - it.globalOrdinal - 1 } ?: listing.count,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            if (failure.toTimelineReaderFailure() == null) throw failure
            LoadResult.Error(failure)
        }
    }
}

private fun FolderChildPageRow.coverMedia() = com.mudlej.mjgallery.domain.media.MediaTile(
    key = persistedMediaKey(volumeName, coverKind, coverMediaStoreId),
    displayName = coverDisplayName,
    mimeType = coverMimeType,
    width = coverWidth,
    height = coverHeight,
    durationMillis = coverDurationMillis,
    timelineInstant = coverTimelineInstant,
    dateAdded = coverDateAdded,
    generationModified = coverGenerationModified,
    size = coverSize,
)

private fun TimelinePosition.epochDay(zone: ZoneId) =
    Instant.ofEpochMilli(timelineInstant).atZone(zone).toLocalDate().toEpochDay()

private fun parseFolderStableKey(value: String): FolderId? {
    if (!value.startsWith("folder:")) return null
    val lengthEnd = value.indexOf(':', 7).takeIf { it > 7 } ?: return null
    val volumeLength = value.substring(7, lengthEnd).toIntOrNull() ?: return null
    val volumeStart = lengthEnd + 1
    val volumeEnd = volumeStart + volumeLength
    if (volumeEnd >= value.length || value.getOrNull(volumeEnd) != ':') return null
    val pathLengthEnd = value.indexOf(':', volumeEnd + 1).takeIf { it > volumeEnd + 1 } ?: return null
    val pathLength = value.substring(volumeEnd + 1, pathLengthEnd).toIntOrNull() ?: return null
    val path = value.substring(pathLengthEnd + 1)
    if (path.length != pathLength) return null
    return runCatching { FolderId(value.substring(volumeStart, volumeEnd), path) }.getOrNull()
}
