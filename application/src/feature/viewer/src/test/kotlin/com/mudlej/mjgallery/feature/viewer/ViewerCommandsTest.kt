package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.COPY
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.DELETE_FOREVER
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.DETAILS
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.EDIT
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.HIDE
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.LOCK
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.MOVE
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.RESTORE
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.SHARE
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.TRASH
import com.mudlej.mjgallery.feature.viewer.ViewerCommand.UNHIDE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ViewerCommandsTest {
    private val album = AlbumId("external_primary", "Pictures/Trips/")

    @Test fun `every gallery collection offers the island and Copy, Move and Hide in the menu`() {
        listOf(MediaCollectionMembership.Timeline, MediaCollectionMembership.Album(album)).forEach { membership ->
            assertEquals(ViewerCommands(listOf(SHARE, DETAILS, TRASH), listOf(COPY, MOVE, HIDE)),
                viewerCommands(membership, details = true, transfers = true, playing = false))
            assertEquals(ViewerCommands(emptyList(), listOf(SHARE, DETAILS, TRASH, COPY, MOVE, HIDE)),
                viewerCommands(membership, details = true, transfers = true, playing = true))
        }
        assertEquals(ViewerCommands(listOf(SHARE, TRASH), listOf(HIDE)),
            viewerCommands(MediaCollectionMembership.Timeline, details = false, transfers = false, playing = false))
    }

    @Test fun `a gallery item can be locked from the menu, and a locked item offers no action at all`() {
        listOf(MediaCollectionMembership.Timeline, MediaCollectionMembership.Album(album)).forEach { membership ->
            assertEquals(ViewerCommands(listOf(SHARE, DETAILS, TRASH), listOf(COPY, MOVE, HIDE, LOCK)),
                viewerCommands(membership, details = true, transfers = true, playing = false, lock = true))
        }
        listOf(MediaCollectionMembership.Hidden(), MediaCollectionMembership.Trash()).forEach { membership ->
            val commands = viewerCommands(membership, details = true, transfers = true, playing = false, lock = true)
            assertEquals(false, LOCK in commands.island + commands.menu)
        }
        for (playing in listOf(false, true)) assertEquals(ViewerCommands(emptyList(), emptyList()),
            viewerCommands(MediaCollectionMembership.Locked, details = true, transfers = true, playing = playing, edit = true, lock = true))
    }

    @Test fun `an editable gallery item offers Edit between Share and Details, and it joins the menu while a video plays`() {
        listOf(MediaCollectionMembership.Timeline, MediaCollectionMembership.Album(album)).forEach { membership ->
            assertEquals(ViewerCommands(listOf(SHARE, EDIT, DETAILS, TRASH), listOf(COPY, MOVE, HIDE)),
                viewerCommands(membership, details = true, transfers = true, playing = false, edit = true))
            assertEquals(ViewerCommands(emptyList(), listOf(SHARE, EDIT, DETAILS, TRASH, COPY, MOVE, HIDE)),
                viewerCommands(membership, details = true, transfers = true, playing = true, edit = true))
        }
        assertEquals(ViewerCommands(listOf(SHARE, EDIT, TRASH), listOf(HIDE)),
            viewerCommands(MediaCollectionMembership.Timeline, details = false, transfers = false, playing = false, edit = true))
    }

    @Test fun `Trash and Hidden never offer Edit`() {
        listOf(MediaCollectionMembership.Trash(), MediaCollectionMembership.Hidden(), MediaCollectionMembership.Hidden(album))
            .forEach { membership ->
                listOf(false, true).forEach { playing ->
                    val commands = viewerCommands(membership, details = true, transfers = true, playing = playing, edit = true)
                    assertEquals(false, EDIT in commands.island + commands.menu)
                }
            }
    }

    @Test fun `Hidden never offers Copy, Move or Hide, and only individually hidden items unhide`() {
        assertEquals(ViewerCommands(listOf(SHARE, DETAILS, UNHIDE), emptyList()),
            viewerCommands(MediaCollectionMembership.Hidden(), details = true, transfers = true, playing = false))
        assertEquals(ViewerCommands(emptyList(), listOf(SHARE, DETAILS, UNHIDE)),
            viewerCommands(MediaCollectionMembership.Hidden(), details = true, transfers = true, playing = true))
        assertEquals(ViewerCommands(listOf(SHARE, DETAILS), emptyList()),
            viewerCommands(MediaCollectionMembership.Hidden(album), details = true, transfers = true, playing = false))
        assertEquals(ViewerCommands(emptyList(), listOf(SHARE, DETAILS)),
            viewerCommands(MediaCollectionMembership.Hidden(album), details = true, transfers = true, playing = true))
    }

    @Test fun `Trash restores or deletes forever and never shares, hides or transfers`() {
        assertEquals(ViewerCommands(listOf(RESTORE, DETAILS, DELETE_FOREVER), emptyList()),
            viewerCommands(MediaCollectionMembership.Trash(), details = true, transfers = true, playing = false))
        assertEquals(ViewerCommands(emptyList(), listOf(RESTORE, DETAILS, DELETE_FOREVER)),
            viewerCommands(MediaCollectionMembership.Trash(), details = true, transfers = true, playing = true))
    }
}
