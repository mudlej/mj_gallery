package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import arrow.core.right
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoldersScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun seededFolderOpensBeforePagingAndHandoffKeepsGeometry() = show("en", 1f)
    @Test fun arabicLargeTextFolderAndBackRemainOperable() = show("ar", 2f)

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
        compose.onNodeWithContentDescription(folderDescription, substring = true).assertIsDisplayed().performClick()
        val bounds = compose.onNodeWithTag("folders-list").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { assertEquals(listOf(id), opened); assertEquals(0, loaded.get()); release.complete(Unit) }
        compose.waitUntil(5_000) { loaded.get() == 1 }
        assertEquals(bounds, compose.onNodeWithTag("folders-list").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(if (language == "ar") "الرجوع إلى المجلد الأب" else "Back to parent folder")
            .assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }
}
