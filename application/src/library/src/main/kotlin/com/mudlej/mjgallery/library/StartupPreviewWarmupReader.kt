package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.currentFolderSortKeyVersion
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

interface StartupPreviewWarmupReader {
    suspend fun albumCovers(revision: Long, limit: Int): Either<TimelineReaderFailure, List<MediaTile>>
    suspend fun rootFolderCovers(revision: Long, localeTag: String, timeZoneId: String, limit: Int):
        Either<TimelineReaderFailure, List<MediaTile>>
    suspend fun timelineStart(query: TimelineQuery, revision: Long, limit: Int): Either<TimelineReaderFailure, List<MediaTile>>
}

@Singleton
class RoomStartupPreviewWarmupReader @Inject internal constructor(
    private val database: LibraryDatabase,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : StartupPreviewWarmupReader {
    override suspend fun albumCovers(revision: Long, limit: Int) = read(revision, limit) {
        database.albumDao().catalogStart(revision, limit).map { it.toCatalogItem(0, revision).summary.cover }
    }

    override suspend fun rootFolderCovers(revision: Long, localeTag: String, timeZoneId: String, limit: Int) =
        read(revision, limit) { snapshot ->
            if (database.folderDao().collectionSortKeyVersion() != currentFolderSortKeyVersion()) {
                return@read null
            }
            FolderListing(database, snapshot, FolderQuery(null, localeTag, timeZoneId))
                .apply { prepare() }.directoryCovers(limit)
        }

    override suspend fun timelineStart(query: TimelineQuery, revision: Long, limit: Int) = withContext(ioDispatcher) {
        require(limit > 0)
        try {
            val dao = database.timelineDao()
            val snapshot = dao.presentationSnapshot()?.takeIf { it.phase == AccessPhase.READY }
                ?: return@withContext TimelineReaderFailure.NOT_READY.left()
            if (snapshot.presentationRevision != revision) return@withContext TimelineReaderFailure.STALE_GENERATION.left()
            val rows = if (query.field == MediaSortField.DATE_TAKEN) query.startRows(dao, revision, limit).map { it.media() }
                else OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, query.field, query.direction, revision)
                    .start(limit).map(SortedRow::media)
            if (!dao.presentationSnapshot().matches(snapshot)) TimelineReaderFailure.STALE_GENERATION.left()
            else rows.right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            (failure.toTimelineReaderFailure() ?: throw failure).left()
        }
    }

    private suspend fun read(
        revision: Long,
        limit: Int,
        block: suspend (com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot) -> List<MediaTile>?,
    ): Either<TimelineReaderFailure, List<MediaTile>> = withContext(ioDispatcher) {
        require(limit > 0)
        try {
            val snapshot = database.albumDao().presentationSnapshot()
                ?.takeIf { it.phase == AccessPhase.READY && it.albumMetadataReady }
                ?: return@withContext TimelineReaderFailure.NOT_READY.left()
            if (snapshot.presentationRevision != revision) return@withContext TimelineReaderFailure.STALE_GENERATION.left()
            val covers = block(snapshot) ?: return@withContext TimelineReaderFailure.NOT_READY.left()
            if (!database.albumDao().presentationSnapshot().matchesAlbum(snapshot)) {
                return@withContext TimelineReaderFailure.STALE_GENERATION.left()
            }
            covers.right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            (failure.toTimelineReaderFailure() ?: throw failure).left()
        }
    }
}
