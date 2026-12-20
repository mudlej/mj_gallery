package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.library.db.LibraryDatabase

internal class TrashPagingSource(
    private val database: LibraryDatabase,
    private val query: String,
    private val field: TrashSortField,
    private val direction: TimelineDirection,
) : PagingSource<Int, TrashItem>() {
    @Volatile private var loadedCount = -1

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TrashItem> = try {
        database.withTransaction<LoadResult<Int, TrashItem>> {
            val requested = params.key ?: 0
            val start = if (params is LoadParams.Prepend) (requested - params.loadSize).coerceAtLeast(0) else requested
            val size = if (params is LoadParams.Prepend) requested - start else params.loadSize
            val dao = database.trashDao()
            val count = dao.count(SimpleSQLiteQuery("SELECT COUNT(*)" + filteredTrash(query), trashArgs(query)))
            if (params is LoadParams.Refresh) loadedCount = count
            else if (loadedCount >= 0 && count != loadedCount) return@withTransaction LoadResult.Invalid()
            val offset = start.coerceAtMost((count - 1).coerceAtLeast(0))
            val rows = dao.rows(SimpleSQLiteQuery("SELECT m.*" + filteredTrash(query) + trashOrder(field, direction) + " LIMIT ? OFFSET ?",
                arrayOf(*trashArgs(query), size, offset)))
            LoadResult.Page(rows.mapIndexed { index, row -> row.item().copy(globalOrdinal = offset + index) },
                prevKey = offset.takeIf { it > 0 }, nextKey = (offset + rows.size).takeIf { it < count },
                itemsBefore = offset, itemsAfter = (count-offset-rows.size).coerceAtLeast(0))
        }
    } catch (failure: SQLiteException) {
        val typed = failure.toTimelineReaderFailure() ?: throw failure
        LoadResult.Error(TrashPagingFailure(typed))
    }
    override fun getRefreshKey(state: PagingState<Int, TrashItem>): Int? =
        state.anchorPosition?.let { state.closestItemToPosition(it)?.globalOrdinal }
}
class TrashPagingFailure(val failure: TimelineReaderFailure) : RuntimeException(failure.name)
