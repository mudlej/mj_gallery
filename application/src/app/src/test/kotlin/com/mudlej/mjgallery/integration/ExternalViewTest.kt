package com.mudlej.mjgallery.integration

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.library.TimelineReaderFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExternalViewTest {
    private fun tile(volume: String = "external_primary", id: Long = 42) =
        MediaTile(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull()!!, "a.jpg", "image/jpeg", 40, 30, 0, 1, 1, 7, 99)

    private val album = AlbumId("external_primary", "DCIM/Camera/")
    private val item = tile()
    private val visible: Either<TimelineReaderFailure, Boolean> = Either.Right(false)
    private val hidden: Either<TimelineReaderFailure, Boolean> = Either.Right(true)
    private val failed: Either<TimelineReaderFailure, Boolean> = Either.Left(TimelineReaderFailure.NOT_READY)

    @Test fun `a visible library item opens in the viewer unless it is a secure review`() {
        assertEquals(ViewTarget.Library(item, album), libraryViewTarget(item, album.relativePath, visible, null, secure = false))
        assertEquals(ViewTarget.Outside, libraryViewTarget(item, album.relativePath, visible, null, secure = true))
    }

    @Test fun `hidden items stay outside for viewing and are refused for secure review`() {
        assertEquals(ViewTarget.Outside, libraryViewTarget(item, album.relativePath, hidden, null, secure = false))
        assertEquals(ViewTarget.Refused, libraryViewTarget(item, album.relativePath, hidden, null, secure = true))
    }

    @Test fun `a failed hidden read does not let a secure review draw`() {
        assertEquals(ViewTarget.Outside, libraryViewTarget(item, album.relativePath, failed, null, secure = false))
        assertEquals(ViewTarget.Refused, libraryViewTarget(item, album.relativePath, failed, null, secure = true))
    }

    @Test fun `locked items, albums and folders are refused for secure review`() {
        val other = tile(id = 43)
        assertEquals(ViewTarget.Refused, libraryViewTarget(item, album.relativePath, visible, ShareLock.Items(listOf(item.key)), secure = true))
        assertEquals(ViewTarget.Outside, libraryViewTarget(other, album.relativePath, visible, ShareLock.Items(listOf(item.key)), secure = true))
        assertEquals(ViewTarget.Refused, libraryViewTarget(item, album.relativePath, visible, ShareLock.Album(album), secure = true))
        assertEquals(ViewTarget.Refused, libraryViewTarget(item, "DCIM/Camera/2024/", visible,
            ShareLock.Folder(FolderId("external_primary", "DCIM/")), secure = true))
        assertEquals(ViewTarget.Outside, libraryViewTarget(item, "Pictures/", visible,
            ShareLock.Folder(FolderId("external_primary", "DCIM/")), secure = true))
        assertEquals(ViewTarget.Outside, libraryViewTarget(item, album.relativePath, visible,
            ShareLock.Folder(FolderId("1234-abcd", "DCIM/")), secure = true))
    }

    @Test fun `a lock does not change ordinary viewing`() {
        assertEquals(ViewTarget.Library(item, album),
            libraryViewTarget(item, album.relativePath, visible, ShareLock.Items(listOf(item.key)), secure = false))
    }
}
