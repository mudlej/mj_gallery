package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaDao

internal class FolderMediaRows(
    private val dao: OrderedMediaDao,
    private val revision: Long,
    private val direction: TimelineDirection,
    private val field: MediaSortField,
) {
    fun of(volume: String, path: String) =
        OrderedMediaRows(dao, MediaScope(volume, path, folderRoot = path.isEmpty()), field, direction, revision)
}
