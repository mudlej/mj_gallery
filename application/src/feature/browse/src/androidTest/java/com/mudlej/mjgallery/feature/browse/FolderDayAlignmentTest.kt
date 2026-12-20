package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.preferences.MediaGridDensity
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FolderDayAlignmentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun photosKeepTheirColumnsWhenTheLoadedSliceStartsInsideADay() {
        val all = (0 until 24).map { index -> media(index) }
        val pages = show(all, 0)
        val first = bounds(0)
        assertEquals(first.top, bounds(1).top, 1f)
        assertTrue(bounds(2).top > first.top)
        assertEquals(first.left, bounds(4).left, 1f)
        assertTrue(bounds(2).left < first.left)
        val third = bounds(2)

        compose.runOnIdle { pages.value = PagingData.from(all.drop(2)) }
        compose.waitForIdle()
        assertEquals(third.left, bounds(2).left, 1f)
        assertEquals(first.left, bounds(4).left, 1f)
    }

    @Test fun earlierPagesArrivingKeepTheTopPhotoInPlace() {
        val all = (0 until 120).map { index -> media(index) }
        val pages = show(all.drop(40), 40)
        val top = bounds(40)
        val next = bounds(41)
        assertEquals(top.top, next.top, 1f)
        assertTrue(next.left > top.left)

        compose.runOnIdle { pages.value = PagingData.from(all) }
        compose.waitForIdle()
        assertEquals(top.top, bounds(40).top, 1f)
        assertEquals(top.left, bounds(40).left, 1f)
    }

    private fun show(initial: List<FolderPagingItem>, anchor: Int): MutableStateFlow<PagingData<FolderPagingItem>> {
        val content = FoldersState.Content(
            IDENTITY,
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            LibraryVisibility(1, mapOf("external_primary" to "v1")),
            FIRST + 120,
            FolderViewport(media(anchor).item.target(), 0),
            initial,
        )
        val pages = MutableStateFlow(PagingData.from(initial))
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(
                    folder = QUERY.folder,
                    state = content,
                    items = items,
                    pagingIdentity = IDENTITY,
                    preview = TimelinePreview { _, _, _, _, _ -> },
                    onOpenFolder = {},
                    onBack = {},
                    onOpenSettings = {},
                    onRequestAccess = {},
                    onRetry = {},
                    onAnchorChanged = { _, _ -> },
                    layoutRegions = emptyList(),
                    mediaGridConfiguration = MediaGridConfiguration(MediaGridDensity.FOUR),
                    onMediaGridDensityChanged = { TimelineGridPreferenceWriteResult.SAVED },
                )
            }
        }
        compose.waitForIdle()
        return pages
    }

    private fun bounds(index: Int): Rect = compose.onNodeWithContentDescription("day-${FIRST + index}.jpg", substring = true)
        .fetchSemanticsNode().boundsInRoot

    private fun media(index: Int): FolderPagingItem {
        val identity = IDENTITY
        val id = FIRST + index + 1L
        val key = MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!
        val media = MediaTile(key, "day-${FIRST + index}.jpg", "image/jpeg", 32, 32, 0, 100_000 - id, id, 1, 128)
        val item = TimelinePageItem(media, TimelinePosition(100_000 - id, id, key), FIRST + index, identity.revision, 0, false)
        return FolderPagingItem(identity, FolderPageItem(FolderEntry.Media(item, 8, FIRST + index), FIRST + index, identity.revision))
    }

    private companion object {
        const val FIRST = 6
        val QUERY = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        val IDENTITY = FolderIdentity(1, QUERY, 1)
    }
}
