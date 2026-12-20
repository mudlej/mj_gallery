package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MemoryStoryMenuTest {
    private val photo = storyTile(1)
    private val video = storyTile(2, MediaKind.VIDEO, "video/mp4", 6_000)

    @Test
    fun `a photo offers favorite details wallpaper hide trash and open in album`() {
        assertEquals(
            listOf(
                MemoryStoryMenuAction.FAVORITE,
                MemoryStoryMenuAction.DETAILS,
                MemoryStoryMenuAction.WALLPAPER,
                MemoryStoryMenuAction.HIDE,
                MemoryStoryMenuAction.TRASH,
                MemoryStoryMenuAction.OPEN_IN_ALBUM,
            ),
            memoryStoryMenuActions(photo, false),
        )
        assertEquals(
            listOf(
                MemoryStoryMenuAction.UNFAVORITE,
                MemoryStoryMenuAction.DETAILS,
                MemoryStoryMenuAction.WALLPAPER,
                MemoryStoryMenuAction.HIDE,
                MemoryStoryMenuAction.TRASH,
                MemoryStoryMenuAction.OPEN_IN_ALBUM,
            ),
            memoryStoryMenuActions(photo, true),
        )
    }

    @Test
    fun `an unknown favorite state leaves out the favorite action`() {
        assertEquals(
            listOf(
                MemoryStoryMenuAction.DETAILS,
                MemoryStoryMenuAction.WALLPAPER,
                MemoryStoryMenuAction.HIDE,
                MemoryStoryMenuAction.TRASH,
                MemoryStoryMenuAction.OPEN_IN_ALBUM,
            ),
            memoryStoryMenuActions(photo, null),
        )
    }

    @Test
    fun `a video has no wallpaper action`() {
        assertEquals(
            listOf(
                MemoryStoryMenuAction.FAVORITE,
                MemoryStoryMenuAction.DETAILS,
                MemoryStoryMenuAction.HIDE,
                MemoryStoryMenuAction.TRASH,
                MemoryStoryMenuAction.OPEN_IN_ALBUM,
            ),
            memoryStoryMenuActions(video, false),
        )
    }
}
