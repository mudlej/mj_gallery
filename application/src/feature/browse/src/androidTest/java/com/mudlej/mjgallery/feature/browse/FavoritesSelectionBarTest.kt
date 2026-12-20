package com.mudlej.mjgallery.feature.browse

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoritesSelectionBarTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tiles = (1L..3L).map { id ->
        MediaTile(key(id), "fav-$id.jpg", "image/jpeg", 40, 40, 0, 1_700_000_000_000L - id * 1_000, 1, 1, 10)
    }
    private val state = MediaSelectionState(tiles.associateBy { it.key }, verified = true)

    @Test fun favoritesSelectionOffersUnfavoriteInPlaceOfTrash() {
        var removed = 0
        val trashed = mutableListOf<List<MediaTile>>()
        compose.setContent {
            MaterialTheme {
                MediaSelectionBar(state, {}, {}, {}, onTrash = { trashed += it },
                    favorite = SelectionFavorite(SelectionFavoriteLookup.AllFavorite, toggle = {}, remove = { removed++ }),
                    unfavoriteFirst = true)
            }
        }
        compose.onNodeWithTag("selection-unfavorite").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, removed) }
        val trash = context.getString(R.string.browse_trash)
        assertTrue(compose.onAllNodesWithContentDescription(trash).fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertTrue(trashed.isEmpty()) }
    }

    @Test fun otherPagesKeepTrashFirst() {
        compose.setContent {
            MaterialTheme {
                MediaSelectionBar(state, {}, {}, {},
                    favorite = SelectionFavorite(SelectionFavoriteLookup.AllFavorite, toggle = {}, remove = {}))
            }
        }
        val trash = context.getString(R.string.browse_trash)
        assertEquals(1, compose.onAllNodesWithContentDescription(trash).fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodes(hasTestTag("selection-unfavorite")).fetchSemanticsNodes().isEmpty())
    }

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
}
