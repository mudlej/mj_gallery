package com.mudlej.mjgallery.feature.browse

import android.graphics.Bitmap
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.paging.PagingData
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.preferences.MediaGridDensity
import arrow.core.right
import java.util.Locale
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoldersScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun seededFolderOpensBeforePagingAndHandoffKeepsGeometry() = show("en", 1f)
    @Test fun arabicLargeTextFolderAndBackRemainOperable() = show("ar", 2f)

    @Test fun hierarchyStaysInRowsWhileLooseMediaDensityChanges() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        val identity = FolderIdentity(1, query, 1)
        val directory = FolderPagingItem(identity, directoryItem(1))
        val media = (1L..8L).mapIndexed { ordinal, id -> mediaItem(identity, id, ordinal + 1) }
        val values = listOf(directory) + media
        val content = FoldersState.Content(
            identity,
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            LibraryVisibility(1, mapOf("external_primary" to "v1")),
            values.size,
            FolderViewport(directory.item.target(), 0),
            values,
        )
        val density = mutableStateOf(MediaGridDensity.TWO)
        compose.setContent {
            val items = flowOf(PagingData.from(values)).collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(
                    folder = query.folder,
                    state = content,
                    items = items,
                    pagingIdentity = identity,
                    preview = TimelinePreview { _, _, _, _, _ -> },
                    onOpenFolder = {},
                    onBack = {},
                    onOpenSettings = {},
                    onRequestAccess = {},
                    onRetry = {},
                    onAnchorChanged = { _, _ -> },
                    layoutRegions = emptyList(),
                    mediaGridConfiguration = MediaGridConfiguration(density.value),
                    onMediaGridDensityChanged = {
                        density.value = it
                        TimelineGridPreferenceWriteResult.SAVED
                    },
                )
            }
        }
        compose.onNodeWithTag("folders-list").assertIsDisplayed()
        val first = compose.onNodeWithContentDescription("photo-1.jpg", substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithContentDescription("photo-2.jpg", substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top, 1f)

        compose.onNodeWithContentDescription("Grid").assertDoesNotExist()
        compose.onNodeWithContentDescription("Folder Trips,", substring = true).assertIsDisplayed()
        compose.runOnIdle { density.value = MediaGridDensity.FOUR }
        val fourth = compose.onNodeWithContentDescription("photo-4.jpg", substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val reflowedFirst = compose.onNodeWithContentDescription("photo-1.jpg", substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(reflowedFirst.top, fourth.top, 1f)
    }

    @Test fun arabicInitialErrorAndRetainedStaleContentAreExplicitAndAccessible() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "ar", "UTC")
        val identity = FolderIdentity(1, query, 1)
        val item = FolderPagingItem(identity, directoryItem(1))
        val content = FoldersState.Content(
            identity,
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            LibraryVisibility(1, mapOf("external_primary" to "v1")),
            1,
            FolderViewport(item.item.target(), 0),
            listOf(item),
            outdated = true,
            refreshFailed = true,
        )
        var state by mutableStateOf<FoldersState>(FoldersState.Unavailable)
        var retries = 0
        compose.setContent {
            val base = LocalContext.current
            val configuration = Configuration(LocalConfiguration.current).apply {
                setLocale(Locale.forLanguageTag("ar"))
            }
            val context = base.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides configuration,
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                val items = flowOf(PagingData.empty<FolderPagingItem>()).collectAsLazyPagingItems()
                MjGalleryTheme {
                    FoldersScreen(query.folder, state, items, null, TimelinePreview { _, _, _, _, _ -> },
                        {}, {}, {}, {}, { retries++ }, { _, _ -> }, emptyList())
                }
            }
        }
        compose.onNodeWithText("تعذر التحقق من المجلدات. حاول مجددًا أو ارجع.").assertIsDisplayed()
        compose.runOnIdle { state = content }
        val stale = "يتم عرض محتوى المجلد المحفوظ. فشل التحديث."
        compose.onNodeWithText(stale).assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, stale))
            .assertIsDisplayed()
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { directory ->
            val output = File(directory).apply { mkdirs() }.resolve("folder-stale-ar.png")
            output.outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.onNodeWithContentDescription("إعادة محاولة تحميل المجلد").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun appendFailureKeepsFolderContentAndOffersOnlyThePagingRetry() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        val identity = FolderIdentity(1, query, 1)
        val item = mediaItem(identity)
        val source = AppendFailureSource(item)
        val pages = Pager(PagingConfig(pageSize = 1, initialLoadSize = 1, prefetchDistance = 1)) { source }.flow
        val content = FoldersState.Content(
            identity,
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            LibraryVisibility(1, mapOf("external_primary" to "v1")),
            2,
            FolderViewport(item.item.target(), 0),
            listOf(item),
        )
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(query.folder, content, items, identity, TimelinePreview { _, _, _, _, _ -> },
                    {}, {}, {}, {}, {}, { _, _ -> }, emptyList())
            }
        }
        compose.onNodeWithContentDescription("photo.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry loading more").assertIsDisplayed()
        compose.onNodeWithText("Showing saved folder content. Refresh failed.").assertDoesNotExist()
        val loads = source.appendLoads.get()
        compose.onNodeWithText("Retry loading more").performClick()
        compose.waitUntil(5_000) { source.appendLoads.get() > loads }
        assertTrue(source.appendLoads.get() >= 2)
    }

    @Test fun pagingRefreshFailureKeepsContentWithStaleDisclosureAndDedicatedRetry() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        val identity = FolderIdentity(1, query, 1)
        val item = mediaItem(identity)
        val source = RefreshFailureSource()
        val pages = Pager(PagingConfig(pageSize = 1, initialLoadSize = 1)) { source }.flow
        val content = FoldersState.Content(
            identity,
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            LibraryVisibility(1, mapOf("external_primary" to "v1")),
            1,
            FolderViewport(item.item.target(), 0),
            listOf(item),
        )
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(query.folder, content, items, identity, TimelinePreview { _, _, _, _, _ -> },
                    {}, {}, {}, {}, {}, { _, _ -> }, emptyList())
            }
        }
        compose.onNodeWithContentDescription("photo.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Showing saved folder content. Refresh failed.").assertIsDisplayed()
        compose.onNodeWithText("Retry refreshing folder").assertIsDisplayed()
        compose.onNodeWithText("Retry loading more").assertDoesNotExist()
        val loads = source.refreshLoads.get()
        compose.onNodeWithText("Retry refreshing folder").performClick()
        compose.waitUntil(5_000) { source.refreshLoads.get() > loads }
    }

    @Test fun scrolledParentReturnsAtTheSameStableRowWithoutReopening() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(scope, 200, 1,
            visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))))
        val tile = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "photo.jpg", "image/jpeg", 32, 32, 0, 1000, 1, 1, 128)
        val values = (0 until 200).map { index -> FolderPageItem(FolderEntry.Directory(
            FolderId("external_primary", "Pictures/Folder$index/"), 1, tile), index, 1) }
        var opens = 0
        val reader = object : FolderReader {
            override suspend fun open(query: FolderQuery, target: FolderTarget?) = FolderGeneration(query, 1, 200,
                values.first(), values.take(60), flowOf(PagingData.from(values))).right().also { opens++ }
        }
        val store = ViewModelStore()
        lateinit var model: FoldersViewModel
        var shown by mutableStateOf(true)
        compose.runOnUiThread { model = FoldersViewModel(library, reader, SavedStateHandle()); store.put("folders", model); model.attach(query) }
        try {
            compose.setContent {
                if (shown) {
                    val presentation by model.presentation.collectAsState()
                    val identity = (presentation.state as? FoldersState.Content)?.identity
                    val paging = PagingCollection(identity, presentation.pages).collectAsPresentedPagingCollection()
                    MjGalleryTheme { FoldersScreen(query.folder, presentation.state, paging.items, identity,
                        TimelinePreview { _, _, _, _, _ -> }, {}, {}, {}, {}, {}, model::updateAnchor, emptyList()) }
                }
            }
            compose.waitUntil(5_000) { model.presentation.value.state is FoldersState.Content }
            compose.onNodeWithTag("folders-list").performScrollToIndex(90)
            compose.onNodeWithContentDescription("Folder Folder90,", substring = true).assertIsDisplayed()
            val bounds = compose.onNodeWithContentDescription("Folder Folder90,", substring = true).fetchSemanticsNode().boundsInRoot
            compose.runOnIdle { model.detach(); shown = false }
            compose.runOnIdle { model.attach(query); shown = true }
            assertEquals(bounds, compose.onNodeWithContentDescription("Folder Folder90,", substring = true).fetchSemanticsNode().boundsInRoot)
            compose.runOnIdle { assertEquals(1, opens) }
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun pinnedFoldersReplaceEmptyMessage() {
        val folder = FolderId("external_primary", "Pictures/")
        val directory = directoryItem(1).entry as FolderEntry.Directory
        compose.setContent {
            val items = flowOf(PagingData.empty<FolderPagingItem>()).collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(folder, FoldersState.Empty(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
                    items, null, TimelinePreview { _, _, _, _, _ -> }, {}, {}, {}, {}, {}, { _, _ -> }, emptyList(),
                    headerBlock = { PinnedFoldersSection(listOf(directory), TimelinePreview { _, _, _, _, _ -> },
                        {}, { emptyList() }, "Pinned") })
            }
        }
        compose.onNodeWithText("Pinned").assertIsDisplayed()
        compose.onNodeWithText("No accessible folders").assertDoesNotExist()
    }

    @Test fun expandedPinnedFoldersScrollByDragWhenTheFolderHasNoOtherItems() {
        val first = directoryItem(1).entry as FolderEntry.Directory
        val pinned = (0 until 60).map { first.copy(id = FolderId("external_primary", "Pictures/Folder$it/")) }
        compose.setContent {
            val items = flowOf(PagingData.empty<FolderPagingItem>()).collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(FolderId("external_primary", "Pictures/"),
                    FoldersState.Empty(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
                    items, null, TimelinePreview { _, _, _, _, _ -> }, {}, {}, {}, {}, {}, { _, _ -> }, emptyList(),
                    headerBlock = { PinnedFoldersSection(pinned, TimelinePreview { _, _, _, _, _ -> },
                        {}, { emptyList() }, "Pinned") })
            }
        }
        compose.onNodeWithText("Show all (60)").performClick()
        compose.onNodeWithText("Show less").assertIsNotDisplayed()
        repeat(40) { compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.3f) } }
        compose.onNodeWithContentDescription("Folder Folder59,", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Show less").assertIsDisplayed().performClick()
        compose.onNodeWithText("Show all (60)").assertIsDisplayed()
    }

    @Test fun shortcutMenuOffersPinAndRemovalAndLargeSectionIsBounded() {
        val first = directoryItem(1).entry as FolderEntry.Directory
        val shortcuts = (0 until 6).map { first.copy(id = FolderId("external_primary", "Pictures/Folder$it/")) }
        var removed: FolderId? = null
        compose.setContent {
            MjGalleryTheme {
                ShortcutsSection(shortcuts, TimelinePreview { _, _, _, _, _ -> }, {}, { id ->
                    listOf(MjOverflowItem("Pin folder") {}, MjOverflowItem("Remove from Folders shortcuts") { removed = id })
                })
            }
        }
        compose.onNodeWithContentDescription("Folder Folder0,", substring = true).performTouchInput { longClick() }
        compose.onNodeWithText("Pin folder").assertIsDisplayed()
        compose.onNodeWithText("Remove from Folders shortcuts").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(shortcuts.first().id, removed) }
        compose.onNodeWithContentDescription("Folder Folder5,", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Show all (6)").assertExists().performClick()
        compose.onNodeWithContentDescription("Folder Folder5,", substring = true).assertExists()
        compose.onNodeWithText("Show less").assertExists().performClick()
        compose.onNodeWithContentDescription("Folder Folder5,", substring = true).assertDoesNotExist()
    }

    @Test fun shortcutBackReturnsToRootAndRemovingLastShortcutRestoresHeaderHeight() {
        val shortcut = directoryItem(1).entry as FolderEntry.Directory
        var current by mutableStateOf<FolderId?>(null)
        var showShortcut by mutableStateOf(false)
        compose.setContent {
            val items = flowOf(PagingData.empty<FolderPagingItem>()).collectAsLazyPagingItems()
            MjGalleryTheme {
                FoldersScreen(current, FoldersState.Empty(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
                    items, null, TimelinePreview { _, _, _, _, _ -> }, { current = it }, { current = null },
                    {}, {}, {}, { _, _ -> }, emptyList(),
                    headerBlock = if (current == null && showShortcut) {
                        { ShortcutsSection(listOf(shortcut), TimelinePreview { _, _, _, _, _ -> },
                            { current = it }, { emptyList() }) }
                    } else null)
            }
        }
        val baseline = compose.onNodeWithText("No accessible folders").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { showShortcut = true }
        compose.onNodeWithContentDescription("Folder Trips,", substring = true).performClick()
        compose.onNodeWithContentDescription("Back to parent folder").performClick()
        compose.onNodeWithText("Shortcuts").assertIsDisplayed()
        compose.runOnIdle { showShortcut = false }
        val restored = compose.onNodeWithText("No accessible folders").fetchSemanticsNode().boundsInRoot.top
        assertEquals(baseline, restored, 1f)
    }

    @Test fun pinnedAndShortcutCoversUseCoverPreviewAndRowsKeepTheirActions() {
        val shortcut = directoryItem(1).entry as FolderEntry.Directory
        val pinned = shortcut.copy(id = FolderId("external_primary", "Pictures/Pinned/"))
        var opened: FolderId? = null
        var interactiveCalls = 0
        val interactive = TimelinePreview { _, _, _, _, _ -> interactiveCalls++ }
        val cover = object : CollectionCoverPreview {
            @Composable override fun invoke(collection: CoverCollection, revision: Long, authority: LibraryVisibility?,
                count: Int, primary: MediaTile, description: String, failure: String, edge: Int, modifier: Modifier) {
                Box(modifier.testTag("cover-preview:${(collection as CoverCollection.Folder).id.name}"))
            }
        }
        compose.setContent {
            MjGalleryTheme {
                Column {
                    ShortcutsSection(listOf(shortcut), interactive, { opened = it }, { id ->
                        listOf(MjOverflowItem("Shortcut menu for ${id.name}") {})
                    }, coverPreview = cover, revision = 3)
                    PinnedFoldersSection(listOf(pinned), interactive, { opened = it }, { id ->
                        listOf(MjOverflowItem("Pinned menu for ${id.name}") {})
                    }, "Pinned", coverPreview = cover, revision = 3)
                }
            }
        }
        compose.onNodeWithTag("cover-preview:Trips", useUnmergedTree = true)
            .assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(shortcut.id, opened) }
        compose.onNodeWithTag("cover-preview:Pinned", useUnmergedTree = true)
            .assertIsDisplayed().performTouchInput { longClick() }
        compose.onNodeWithText("Pinned menu for Pinned").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, interactiveCalls) }
    }

    @Test fun identityBasedMenuOpensCompleteWithoutLookup() {
        val entry = directoryItem(1).entry as FolderEntry.Directory
        val unused = java.lang.reflect.Proxy.newProxyInstance(
            com.mudlej.mjgallery.library.Pins::class.java.classLoader,
            arrayOf(com.mudlej.mjgallery.library.Pins::class.java),
        ) { _, method, _ -> error("Unexpected lookup: ${method.name}") } as com.mudlej.mjgallery.library.Pins
        val model = FolderPinViewModel(unused)
        compose.setContent {
            MjGalleryTheme {
                ShortcutsSection(listOf(entry), TimelinePreview { _, _, _, _, _ -> }, {}, { id ->
                    folderPinMenu(id, model, pinned = true, shortcut = true)
                })
            }
        }
        compose.onNodeWithContentDescription("Folder Trips,", substring = true).performTouchInput { longClick() }
        compose.onNodeWithText("Unpin folder").assertIsDisplayed()
        compose.onNodeWithText("Remove from Folders shortcuts").assertIsDisplayed()
    }

    private fun show(language: String, fontScale: Float) {
        val release = CompletableDeferred<Unit>()
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), language, "UTC")
        val id = FolderId("external_primary", "Pictures/Trips/")
        val media = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "photo.jpg", "image/jpeg", 32, 32, 0, 1000, 1, 1, 128)
        val item = FolderPageItem(FolderEntry.Directory(id, 1, media), 0, 1)
        val identity = FolderIdentity(1, query, 1)
        val values = listOf(FolderPagingItem(identity, item))
        val content = FoldersState.Content(identity, MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), null,
            1, FolderViewport(item.target(), 0), values)
        val pages = flow { release.await(); emit(PagingData.from(values)) }
        val loaded = AtomicInteger()
        val opened = mutableListOf<FolderId>()
        var backs = 0
        compose.setContent {
            val base = LocalContext.current
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(language)); this.fontScale = fontScale }
            val context = base.createConfigurationContext(configuration)
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration,
                LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                val items = pages.collectAsLazyPagingItems()
                val count = items.itemCount
                SideEffect { loaded.set(count) }
                MjGalleryTheme {
                    FoldersScreen(query.folder, content, items, identity, TimelinePreview { _, _, _, _, _ -> }, opened::add,
                        { backs++ }, {}, {}, {}, { _, _ -> }, emptyList())
                }
            }
        }
        val folderDescription = "Trips"
        compose.onNodeWithContentDescription(if (language == "ar") "شبكة" else "Grid").assertDoesNotExist()
        compose.onNodeWithContentDescription(folderDescription, substring = true).assertIsDisplayed().performClick()
        val bounds = compose.onNodeWithTag("folders-list").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { assertEquals(listOf(id), opened); assertEquals(0, loaded.get()); release.complete(Unit) }
        compose.waitUntil(5_000) { loaded.get() == 1 }
        assertEquals(bounds, compose.onNodeWithTag("folders-list").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(if (language == "ar") "الرجوع إلى المجلد الأب" else "Back to parent folder")
            .assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    private fun directoryItem(revision: Long): FolderPageItem {
        val media = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "photo.jpg", "image/jpeg", 32, 32, 0, 1000, 1, 1, 128)
        return FolderPageItem(FolderEntry.Directory(
            FolderId("external_primary", "Pictures/Trips/"), 1, media), 0, revision)
    }

    private fun mediaItem(identity: FolderIdentity): FolderPagingItem {
        val key = MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!
        val media = MediaTile(key, "photo.jpg", "image/jpeg", 32, 32, 0, 1000, 1, 1, 128)
        return FolderPagingItem(identity, FolderPageItem(FolderEntry.Media(
            TimelinePageItem(media, TimelinePosition(1000, 1, key), 0, identity.revision, 0, true), 2,
        ), 0, identity.revision))
    }

    private fun mediaItem(identity: FolderIdentity, id: Long, ordinal: Int): FolderPagingItem {
        val key = MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!
        val media = MediaTile(key, "photo-$id.jpg", "image/jpeg", 32, 32, 0, 1000 - id, id, 1, 128)
        return FolderPagingItem(identity, FolderPageItem(FolderEntry.Media(
            TimelinePageItem(media, TimelinePosition(1000 - id, id, key), ordinal, identity.revision, 0, ordinal == 1), 8,
        ), ordinal, identity.revision))
    }

    private class AppendFailureSource(
        private val item: FolderPagingItem,
    ) : PagingSource<Int, FolderPagingItem>() {
        val appendLoads = AtomicInteger()

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, FolderPagingItem> = when (params) {
            is LoadParams.Refresh -> LoadResult.Page(listOf(item), null, 1)
            is LoadParams.Append -> {
                appendLoads.incrementAndGet()
                LoadResult.Error(IllegalStateException("controlled append"))
            }
            is LoadParams.Prepend -> LoadResult.Page(emptyList(), null, null)
        }

        override fun getRefreshKey(state: PagingState<Int, FolderPagingItem>): Int? = null
    }

    private class RefreshFailureSource : PagingSource<Int, FolderPagingItem>() {
        val refreshLoads = AtomicInteger()

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, FolderPagingItem> = when (params) {
            is LoadParams.Refresh -> {
                refreshLoads.incrementAndGet()
                LoadResult.Error(IllegalStateException("controlled refresh"))
            }
            is LoadParams.Append, is LoadParams.Prepend -> LoadResult.Page(emptyList(), null, null)
        }

        override fun getRefreshKey(state: PagingState<Int, FolderPagingItem>): Int? = null
    }
}
