package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.MediaSelectionReader
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.SearchFolder
import com.mudlej.mjgallery.library.SearchMediaSnapshot
import com.mudlej.mjgallery.media.PreviewRenderer
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchScreenTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val tiles = listOf(tile(1, "beach one.jpg", 3 * DAY + 10), tile(2, "beach two.jpg", 3 * DAY), tile(3, "beach old.jpg", DAY))

    @Test fun theStartStateFocusesTheFieldWithItsHint() {
        show(mutableStateOf(SearchPresentation(generation = 1)))
        compose.onNodeWithText("Search your library").assertExists()
        compose.onNodeWithText("Find photos, videos, albums, and folders by name.").assertExists()
        compose.onNodeWithText("Search by name", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("library-search").assertIsFocused()
        compose.onNodeWithContentDescription("Back").assertExists()
    }

    @Test fun sectionsFollowInOrderWithCountsAndExpandAndCollapse() {
        val state = mutableStateOf(results(albums = (1..5).map { album("Pictures/Beach $it/") },
            folders = listOf(folder("DCIM/Beach/", "Beach"))))
        show(state)
        val albums = top("search-heading:ALBUMS")
        val folders = top("search-heading:FOLDERS")
        val media = top("search-heading:MEDIA")
        assertTrue("Albums, then Folders, then media", albums < folders && folders < media)
        compose.onNodeWithTag("search-heading:ALBUMS").assert(hasText("5"))
        compose.onNodeWithTag("search-heading:MEDIA").assert(hasText("3"))
        assertEquals(3, count("search-album:"))
        assertEquals(1, count("search-folder:"))
        compose.onNodeWithTag("search-toggle:FOLDERS").assertDoesNotExist()
        compose.onNodeWithText("Show all (5)").performClick()
        compose.waitUntil(5_000) { count("search-album:") == 5 }
        compose.onNodeWithText("Show fewer").performClick()
        compose.waitUntil(5_000) { count("search-album:") == 3 }
        compose.onNodeWithText("Photos and videos").assertExists()
    }

    @Test fun noMatchShowsTheEmptyStateOnlyOnceTheQueryHasFinished() {
        val finished = SearchPresentation(generation = 1, query = "zebra", activeQuery = "zebra",
            snapshot = SearchMediaSnapshot(0, 1, false), collections = SearchCollectionMatches())
        val state = mutableStateOf(finished.copy(snapshot = null))
        show(state)
        compose.onNodeWithText("No matching names").assertDoesNotExist()
        compose.runOnIdle { state.value = finished.copy(query = "zebras") }
        compose.onNodeWithText("No matching names").assertDoesNotExist()
        compose.runOnIdle { state.value = finished }
        compose.onNodeWithText("No matching names").assertExists()
        compose.onNodeWithText("Try a different filename, album, or folder name.").assertExists()
    }

    @Test fun aTileOpensTheViewerOverTheSearchResultsAndRowsOpenTheirIdentity() {
        val opened = mutableListOf<MediaViewingRequest>()
        val albums = mutableListOf<AlbumId>()
        val folders = mutableListOf<FolderId>()
        show(mutableStateOf(results(albums = listOf(album("Pictures/Beach/")), folders = listOf(folder("DCIM/Beach/", "Beach")))),
            opened = opened, callbacks = SearchCallbacks(onOpenAlbum = { albums += it }, onOpenFolder = { folders += it }))
        compose.onNodeWithTag(tileTag(2)).performClick()
        compose.runOnIdle {
            val request = opened.single()
            assertEquals(MediaCollection(MediaCollectionMembership.Search("beach"), TimelineDirection.NEWEST_FIRST,
                MediaSortField.DATE_TAKEN), request.collection)
            assertEquals(tiles[1].key, request.item.key)
        }
        compose.onNodeWithTag("search-album:Pictures/Beach/").performClick()
        compose.onNodeWithTag("search-folder:DCIM/Beach/").performClick()
        compose.runOnIdle {
            assertEquals(listOf(AlbumId("external_primary", "Pictures/Beach/")), albums)
            assertEquals(listOf(FolderId("external_primary", "DCIM/Beach/")), folders)
        }
    }

    @Test fun longPressSelectsAndBackClearsTheSelectionFirst() {
        show(mutableStateOf(results()))
        compose.onNodeWithTag(tileTag(1)).performTouchInput { longClick() }
        compose.waitUntil(5_000) { exists("media-selection-bar") }
        compose.onNodeWithTag("library-search").assertDoesNotExist()
        Espresso.pressBack()
        compose.waitUntil(5_000) { exists("library-search") }
        compose.onNodeWithTag("media-selection-bar").assertDoesNotExist()
    }

    @Test fun typingClearAndTheResultCountReachTheirOwners() {
        val queries = mutableListOf<String>()
        val state = mutableStateOf(results())
        show(state, callbacks = SearchCallbacks(onQuery = { queries += it; state.value = state.value.copy(query = it) }))
        compose.onNodeWithTag("library-search").performTextReplacement("cat")
        compose.runOnIdle { assertEquals("cat", queries.last()) }
        compose.onNodeWithTag("library-search-clear").performClick()
        compose.runOnIdle { assertEquals("", queries.last()) }
        compose.onNodeWithTag("library-search-count").assertExists()
        compose.onNodeWithContentDescription("3 results").assertExists()
    }

    @Test fun headingsAreSemanticHeadingsAndEveryControlIsLabelledAndLargeEnough() {
        show(mutableStateOf(results(albums = (1..4).map { album("Pictures/Beach $it/") }, folders = listOf(folder("DCIM/Beach/", "Beach")))))
        for (tag in listOf("search-heading:ALBUMS", "search-heading:FOLDERS", "search-heading:MEDIA")) {
            assertTrue(tag, compose.onNodeWithTag(tag).fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
        }
        val minimum = with(compose.density) { 48.dp.toPx() } - 0.5f
        for (tag in listOf("library-search-back", "library-search-clear", "search-toggle:ALBUMS", "search-album:Pictures/Beach 1/",
            "search-folder:DCIM/Beach/", "library-search")) {
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue("$tag is at least 48 dp", node.touchBoundsInRoot.height >= minimum && node.touchBoundsInRoot.width >= minimum)
        }
        compose.onNodeWithContentDescription("Clear search").assertExists()
        compose.onNodeWithContentDescription("Folder Beach", substring = true).assertExists()
    }

    @Test fun arabicMirrorsTheSameStructure() {
        show(mutableStateOf(results(albums = (1..4).map { album("Pictures/Beach $it/") }, folders = listOf(folder("DCIM/Beach/", "Beach")))),
            arabic = true)
        val albums = top("search-heading:ALBUMS")
        val folders = top("search-heading:FOLDERS")
        val media = top("search-heading:MEDIA")
        assertTrue(albums < folders && folders < media)
        compose.onNodeWithText("الألبومات").assertExists()
        compose.onNodeWithText("المجلدات").assertExists()
        compose.onNodeWithText("الصور والفيديوهات").assertExists()
        compose.onNodeWithText("عرض الكل", substring = true).assertExists()
        val back = compose.onNodeWithTag("library-search-back").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("library-search").fetchSemanticsNode().boundsInRoot
        assertTrue("Back sits at the start, on the right in Arabic", back.left > field.left)
        assertEquals(3, count("search-album:"))
    }

    private fun show(
        state: MutableState<SearchPresentation>,
        opened: MutableList<MediaViewingRequest> = mutableListOf(),
        callbacks: SearchCallbacks = SearchCallbacks(),
        arabic: Boolean = false,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(if (arabic) Locale("ar") else Locale.ENGLISH)
            setLayoutDirection(if (arabic) Locale("ar") else Locale.ENGLISH)
        }
        val localized = context.createConfigurationContext(configuration)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MediaSelectionViewModel(SelectionReader(tiles)) as T
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration,
                LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                MaterialTheme {
                    val presentation = state.value
                    val pages = remember { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
                    val selection = rememberMediaSelection(factory, true) {}
                    val selected by selection.state.collectAsState()
                    val scope = MediaSelectionScope.Search(presentation.activeQuery)
                    LaunchedEffect(presentation.activeQuery) { selection.ensureScope(scope) }
                    val preview = rememberSelectableMediaPreview(PreviewRenderer { _, modifier -> Box(modifier) }, selection, scope) {
                        opened += searchViewingRequest(presentation.activeQuery, it)
                    }
                    SearchScreen(presentation, pages, selected, preview, TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                        callbacks.copy(onPlaced = { state.value = state.value.copy(positioned = true) },
                            onTerminalPlaced = { state.value = state.value.copy(positioned = true) }),
                        selectionBar = { MediaSelectionBar(selected, selection::clear, selection::retry, {}) },
                        modifier = Modifier.fillMaxSize())
                }
            }
        }
        compose.waitForIdle()
    }

    private fun results(albums: List<AlbumSummary> = emptyList(), folders: List<SearchFolder> = emptyList()) = SearchPresentation(
        generation = 1, query = "beach", activeQuery = "beach", snapshot = SearchMediaSnapshot(tiles.size, 1, false),
        collections = SearchCollectionMatches(albums.map { SearchAlbumMatch(it, AlbumDisplayName(listOf(it.id.ordinaryDisplayName())), false) },
            folders))

    private fun top(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    private fun exists(tag: String) = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag))
        .fetchSemanticsNodes().isNotEmpty()

    private fun count(prefix: String) = compose.onAllNodes(SemanticsMatcher("tag starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun tileTag(id: Long) = "selectable-media:external_primary:IMAGE:$id"

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private fun tile(id: Long, name: String, taken: Long) = MediaTile(key(id), name, "image/jpeg", 40, 40, 0, taken, taken, 1, 100)

    private fun album(path: String) = AlbumSummary(AlbumId("external_primary", path), 2, 1, false, tile(100, "c.jpg", 1))

    private fun folder(path: String, name: String) = SearchFolder(FolderId("external_primary", path), name, 2, tile(101, "f.jpg", 1))

    private class SelectionReader(private val tiles: List<MediaTile>) : MediaSelectionReader {
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) =
            flowOf(tiles.filter { it.key in keys }.right<List<MediaTile>>())
    }

    private companion object { const val DAY = 86_400_000L }
}
