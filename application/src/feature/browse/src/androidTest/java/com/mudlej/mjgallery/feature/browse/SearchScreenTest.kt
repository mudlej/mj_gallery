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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.SearchCollections
import com.mudlej.mjgallery.library.SearchReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.library.MediaSelectionReader
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.SearchFolder
import com.mudlej.mjgallery.library.SearchMediaSnapshot
import com.mudlej.mjgallery.media.PreviewRenderer
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchScreenTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val models = mutableListOf<SearchViewModel>()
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

    @Test fun mediaShowsBeforeAlbumsAndFoldersAndTheCountWaitsForBoth() {
        val state = mutableStateOf(results().copy(collections = null))
        show(state)
        compose.onNodeWithText("Photos and videos").assertExists()
        compose.onNodeWithTag(tileTag(1)).assertExists()
        compose.onNodeWithTag("library-search-count").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(collections = results(albums = listOf(album("Pictures/Beach/"))).collections) }
        compose.onNodeWithTag("search-heading:ALBUMS").assertIsDisplayed()
        compose.onNodeWithContentDescription("4 results").assertExists()
    }

    @Test fun albumsShowWhileMediaIsStillReadingAndNoMatchNeedsBoth() {
        val albums = results(albums = listOf(album("Pictures/Beach/")))
        val state = mutableStateOf(albums.copy(snapshot = null))
        show(state)
        compose.onNodeWithTag("search-heading:ALBUMS").assertIsDisplayed()
        compose.onNodeWithTag("search-heading:MEDIA").assertDoesNotExist()
        compose.onNodeWithTag("library-search-count").assertDoesNotExist()
        compose.runOnIdle { state.value = albums.copy(snapshot = SearchMediaSnapshot(0, 1, false), collections = null) }
        compose.onNodeWithTag("search-results").assertDoesNotExist()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Loading library")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No matching names").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(collections = SearchCollectionMatches()) }
        compose.onNodeWithText("No matching names").assertExists()
    }

    @Test fun tilesAnnounceKindDateTimeFavoriteStateAndNameWithoutAPosition() {
        show(mutableStateOf(results()))
        compose.onNodeWithTag(tileTag(2)).assert(SemanticsMatcher("tile description") {
            val description = it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull().orEmpty()
            description.startsWith("beach two.jpg, photo, ") &&
                " of " !in description
        })
        compose.onNodeWithContentDescription("of 3", substring = true).assertDoesNotExist()
    }

    @Test fun lastViewedTileShowsLabelAndSpokenState() {
        show(mutableStateOf(results()), lastViewed = tiles[0].key)
        compose.onNodeWithTag("timeline-last-viewed", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("last viewed", substring = true).assertExists()
    }

    @Test fun foldersOnSeveralVolumesNameTheirVolume() {
        val camera = "DCIM/Camera/"
        val state = mutableStateOf(results(folders = listOf(folder(camera, "Camera"),
            folder(camera, "Camera", volume = "1234-5678"))))
        show(state)
        val described = compose.onAllNodes(SemanticsMatcher("folder rows") {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith("Folder Camera") == true
        }).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].first() }
        assertEquals(2, described.size)
        assertTrue(described.toString(), described.any { "Internal / " in it } && described.any { "External (" in it && "1234-5678" in it })
        compose.runOnIdle { state.value = results(folders = listOf(folder(camera, "Camera"))) }
        compose.onNodeWithContentDescription("Internal", substring = true).assertDoesNotExist()
    }

    @Test fun showAllSurvivesRetryAndAViewerReturn() {
        val model = model(albums = (1..5).map { album("Pictures/Beach $it/") })
        showModel(model)
        compose.onNodeWithText("Show all (5)").performClick()
        compose.waitUntil(5_000) { count("search-album:") == 5 }
        compose.runOnIdle { model.retry() }
        compose.waitUntil(5_000) { model.presentation.value.positioned }
        assertEquals(5, count("search-album:"))
        compose.runOnIdle {
            model.opened(tiles[0])
            model.returnFromViewer(ViewerReturnRequest("back", MediaCollection(MediaCollectionMembership.Search("beach")),
                tiles[0].searchPosition()))
        }
        compose.waitUntil(5_000) { model.receipt.value != null }
        compose.onNodeWithText("Show fewer").assertExists()
    }

    @Test fun scrollingBackToTheTopClearsTheSavedAnchor() {
        val many = (1L..90L).map { tile(it, "beach $it.jpg", 100L * DAY - it * 1_000) }
        val saved = SavedStateHandle(mapOf("search.query" to "beach"))
        val model = model(tiles = many, saved = saved, albums = listOf(album("Pictures/Beach/")))
        showModel(model)
        compose.waitUntil(5_000) { model.presentation.value.positioned }
        compose.onNodeWithTag("search-results").performScrollToIndex(40)
        compose.waitUntil(5_000) { saved.contains("search.anchor") }
        compose.onNodeWithTag("search-results").performScrollToIndex(0)
        compose.waitUntil(5_000) { !saved.contains("search.anchor") }
    }

    @Test fun fastTypingKeepsEveryCharacterInTheFieldAndTheQuery() {
        val model = model(saved = SavedStateHandle())
        showModel(model, echoLagMillis = 40)
        val typed = "abcdefghijklmnopqrstuvwxyzabcd"
        typed.forEach { compose.onNodeWithTag("library-search").performTextInput(it.toString()) }
        compose.waitUntil(5_000) { model.presentation.value.activeQuery == typed }
        compose.onNodeWithTag("library-search").assert(hasText(typed))
        assertEquals(typed, model.presentation.value.query)
    }

    private fun model(
        tiles: List<MediaTile> = this.tiles,
        saved: SavedStateHandle = SavedStateHandle(mapOf("search.query" to "beach")),
        albums: List<AlbumSummary> = emptyList(),
    ) = compose.runOnUiThread {
        SearchViewModel(Reader(tiles, albums), saved, MutableStateFlow<LibraryState>(LibraryState.Bootstrapping), {}, {},
            rankContext = EmptyCoroutineContext).also {
            it.setNaming(SearchNaming("Internal", "External", Locale.ENGLISH))
            models += it
        }
    }

    @After fun cancelModels() = compose.runOnUiThread { models.forEach { it.viewModelScope.cancel() } }

    private fun showModel(model: SearchViewModel, echoLagMillis: Long = 0) {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MediaSelectionViewModel(SelectionReader(tiles)) as T
        }
        val initial = model.presentation.value
        compose.setContent {
            MaterialTheme {
                val echoes = remember { if (echoLagMillis == 0L) model.presentation else model.presentation.onEach { delay(echoLagMillis) } }
                val presentation by echoes.collectAsState(initial)
                val pages = PagingCollection(presentation.generation, presentation.pages).collectAsPresentedPagingCollection()
                val selection = rememberMediaSelection(factory, true) {}
                val selected by selection.state.collectAsState()
                val preview = rememberSelectableMediaPreview(PreviewRenderer { _, modifier -> Box(modifier) }, selection,
                    MediaSelectionScope.Search(presentation.activeQuery)) {}
                SearchScreen(presentation, pages.items, selected, preview, TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                    SearchCallbacks(onQuery = model::search, onSubmit = model::submit, onRetry = model::retry, onPlaced = model::placed,
                        onTerminalPlaced = model::terminalPlaced, onAnchor = model::updateAnchor, onToggle = model::toggle),
                    selectionBar = { MediaSelectionBar(selected, selection::clear, selection::retry, {}) },
                    modifier = Modifier.fillMaxSize())
            }
        }
        compose.waitForIdle()
    }

    private fun show(
        state: MutableState<SearchPresentation>,
        opened: MutableList<MediaViewingRequest> = mutableListOf(),
        callbacks: SearchCallbacks = SearchCallbacks(),
        arabic: Boolean = false,
        lastViewed: MediaKey? = null,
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
                LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalLastViewedMedia provides remember { mutableStateOf(lastViewed) }) {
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
                            onTerminalPlaced = { state.value = state.value.copy(positioned = true) },
                            onToggle = { section -> state.value = state.value.let {
                                if (section == SearchSection.ALBUMS) it.copy(albumsExpanded = !it.albumsExpanded)
                                else it.copy(foldersExpanded = !it.foldersExpanded)
                            } }),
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

    private fun folder(path: String, name: String, volume: String = "external_primary") =
        SearchFolder(FolderId(volume, path), name, 2, tile(101, "f.jpg", 1))

    private class Reader(private val tiles: List<MediaTile>, private val albums: List<AlbumSummary>) : SearchReader {
        private fun matching(query: String) = searchFold(query.trim()).let { folded ->
            tiles.filter { folded.isNotEmpty() && searchFold(it.displayName).contains(folded) }
        }
        override fun observe(query: String) = flowOf(SearchMediaSnapshot(matching(query).size, 1, false).right())
        override fun paging(query: String, anchor: TimelinePosition?) = flowOf(PagingData.from(matching(query)))
        override suspend fun window(query: String, anchor: TimelinePosition) = matching(query).let { rows ->
            val index = rows.indexOfFirst { it.key == anchor.key }
            ViewerWindow(rows.take(index.coerceAtLeast(0)), rows.getOrNull(index), rows.drop(index + 1), index.coerceAtLeast(0),
                rows.size, 1).right()
        }
        override suspend fun exact(query: String, key: MediaKey) = matching(query).firstOrNull { it.key == key }.right()
        override fun collections() = flowOf(SearchCollections(albums, emptyList(), 1).right())
    }

    private class SelectionReader(private val tiles: List<MediaTile>) : MediaSelectionReader {
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) =
            flowOf(tiles.filter { it.key in keys }.right<List<MediaTile>>())
    }

    private companion object { const val DAY = 86_400_000L }
}
