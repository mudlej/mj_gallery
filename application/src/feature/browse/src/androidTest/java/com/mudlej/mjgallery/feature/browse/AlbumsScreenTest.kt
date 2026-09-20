package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumSummary
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumsScreenTest {
    @get:Rule
    val compose = createComposeRule()
    private val instrumentation by lazy { InstrumentationRegistry.getInstrumentation() }

    @Test
    fun physicalAlbumCardShowsNameAndCountWithoutPathAndOpensByIdentity() {
        val opened = mutableListOf<AlbumId>()
        val identity = AlbumCatalogIdentity(1, 3)
        val album = AlbumId("card", "Pictures/Trips/")
        val catalogItem = AlbumCatalogItem(
            AlbumSummary(album, 2, 2_000, false, tile(1, 2_000)),
            0,
            3,
        )
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(listOf(AlbumCatalogPagingItem(identity, catalogItem))))
            }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumsScreen(
                    state = AlbumsScreenState.Content(
                        FULL,
                        1,
                        identity,
                        AlbumLandingAnchor(album, 0, 0, identity),
                        false,
                    ),
                    items = items,
                    pagingIdentity = identity,
                    preview = EMPTY_PREVIEW,
                    onOpenAlbum = opened::add,
                    onOpenSettings = {},
                    onRequestAccess = {},
                    onRetry = {},
                    onAnchorChanged = {},
                    layoutRegions = emptyList(),
                )
            }
        }

        compose.onNodeWithText("Trips").assertIsDisplayed().performClick()
        compose.onNodeWithText("2 items").assertIsDisplayed()
        compose.onNodeWithText("Pictures/Trips - card").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(album), opened) }
    }

    @Test
    fun albumDetailUsesSharedGridAndProvidesBackControl() {
        val back = AtomicInteger()
        val album = AlbumId("external_primary", "DCIM/Camera/")
        val identity = AlbumContentIdentity(2, 4, album, ZoneId.systemDefault().id)
        val day = LocalDate.now().toEpochDay()
        val first = pageItem(1, 2_000, 0, day, true, 4)
        val second = pageItem(2, 1_000, 1, day - 1, true, 4)
        compose.setContent {
            val items = remember {
                flowOf(
                    PagingData.from(
                        listOf(
                            AlbumMediaPagingItem(identity, first),
                            AlbumMediaPagingItem(identity, second),
                        ),
                    ),
                )
            }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumDetailScreen(
                    album = album,
                    state = AlbumDetailScreenState.Content(
                        album,
                        FULL,
                        2,
                        identity,
                        AlbumMediaAnchor(first.position, 0, 0, identity),
                        AlbumDetailPlacement.START_GROUP_HEADER,
                        false,
                    ),
                    items = items,
                    pagingIdentity = identity,
                    preview = EMPTY_PREVIEW,
                    onBack = { back.incrementAndGet() },
                    onRequestAccess = {},
                    onRetry = {},
                    onAnchorChanged = {},
                )
            }
        }

        compose.onNodeWithTag("album-media-grid").assertIsDisplayed()
        compose.onNodeWithText("Camera").assertIsDisplayed()
        compose.onNodeWithText("DCIM/Camera - external_primary").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to Albums").performClick()
        compose.runOnIdle { assertEquals(1, back.get()) }
    }

    @Test
    fun catalogInitialRefreshFailureIsExplicitAndRetryable() {
        val identity = AlbumCatalogIdentity(3, 5)
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val factory = ControlledPagingFactory<AlbumCatalogPagingItem>(emptyList(), initiallyFailing = true)
        compose.setContent {
            val items = remember { factory.pages() }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumsScreen(
                    AlbumsScreenState.Content(
                        FULL,
                        1,
                        identity,
                        AlbumLandingAnchor(album, 0, 0, identity),
                        false,
                    ),
                    items,
                    identity,
                    EMPTY_PREVIEW,
                    {},
                    {},
                    {},
                    {},
                    {},
                    emptyList(),
                )
            }
        }

        compose.onNodeWithText("Albums could not be loaded. No unverified collection is shown.")
            .assertIsDisplayed()
        compose.onNodeWithText("No albums").assertDoesNotExist()
        val loads = factory.loadCount()
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) { factory.loadCount() > loads }
    }

    @Test
    fun catalogRefreshFailureRetainsPreviouslyLoadedCards() {
        val identity = AlbumCatalogIdentity(4, 6)
        val album = AlbumId("external_primary", "Pictures/Cached/")
        val value = AlbumCatalogPagingItem(
            identity,
            AlbumCatalogItem(AlbumSummary(album, 1, 1_000, false, tile(9, 1_000)), 0, 6),
        )
        val factory = ControlledPagingFactory(listOf(value), initiallyFailing = false)
        compose.setContent {
            val items = remember { factory.pages() }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumsScreen(
                    AlbumsScreenState.Content(
                        FULL,
                        1,
                        identity,
                        AlbumLandingAnchor(album, 0, 0, identity),
                        false,
                    ),
                    items,
                    identity,
                    EMPTY_PREVIEW,
                    {},
                    {},
                    {},
                    {},
                    {},
                    emptyList(),
                )
            }
        }
        compose.onNodeWithText("Cached").assertIsDisplayed()
        factory.fail.set(true)
        factory.sources.last().invalidate()

        compose.onNodeWithText("Cached").assertIsDisplayed()
        compose.onNodeWithText("Albums could not be loaded. No unverified collection is shown.").assertDoesNotExist()
        val loads = factory.loadCount()
        compose.onNodeWithContentDescription("Retry refreshing Albums").performClick()
        compose.waitUntil(5_000) { factory.loadCount() > loads }
    }

    @Test
    fun detailInitialRefreshFailureIsExplicitAndRetryable() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(5, 7, album, "UTC")
        val item = pageItem(1, 2_000, 0, 0, true, 7)
        val factory = ControlledPagingFactory<AlbumMediaPagingItem>(emptyList(), initiallyFailing = true)
        compose.setContent {
            val items = remember { factory.pages() }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumDetailScreen(
                    album,
                    AlbumDetailScreenState.Content(
                        album,
                        FULL,
                        1,
                        identity,
                        AlbumMediaAnchor(item.position, 0, 0, identity),
                        AlbumDetailPlacement.START_GROUP_HEADER,
                        false,
                    ),
                    items,
                    identity,
                    EMPTY_PREVIEW,
                    {},
                    {},
                    {},
                    {},
                )
            }
        }

        compose.onNodeWithText("This exact album could not be loaded. No unverified media is shown.")
            .assertIsDisplayed()
        compose.onNodeWithText("Album is empty").assertDoesNotExist()
        val loads = factory.loadCount()
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) { factory.loadCount() > loads }
    }

    @Test
    fun detailRefreshFailureRetainsPreviouslyLoadedMedia() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(6, 8, album, "UTC")
        val item = pageItem(1, 2_000, 0, 0, true, 8)
        val factory = ControlledPagingFactory(
            listOf(AlbumMediaPagingItem(identity, item)),
            initiallyFailing = false,
        )
        compose.setContent {
            val items = remember { factory.pages() }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumDetailScreen(
                    album,
                    AlbumDetailScreenState.Content(
                        album,
                        FULL,
                        1,
                        identity,
                        AlbumMediaAnchor(item.position, 0, 0, identity),
                        AlbumDetailPlacement.START_GROUP_HEADER,
                        false,
                    ),
                    items,
                    identity,
                    EMPTY_PREVIEW,
                    {},
                    {},
                    {},
                    {},
                )
            }
        }
        compose.onNodeWithContentDescription("1.jpg", substring = true).assertIsDisplayed()
        factory.fail.set(true)
        factory.sources.last().invalidate()

        compose.onNodeWithContentDescription("1.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This exact album could not be loaded. No unverified media is shown.").assertDoesNotExist()
        val loads = factory.loadCount()
        compose.onNodeWithContentDescription("Retry this album").performClick()
        compose.waitUntil(5_000) { factory.loadCount() > loads }
    }

    @Test
    fun deepCatalogPlacementSuppressesIncidentalAnchorsAcrossRecreation() {
        val identity = AlbumCatalogIdentity(7, 9)
        val values = (0 until 100).map { ordinal ->
            val album = AlbumId("external_primary", "Pictures/Album$ordinal/")
            AlbumCatalogPagingItem(
                identity,
                AlbumCatalogItem(
                    AlbumSummary(album, 1, 10_000L - ordinal, false, tile(ordinal + 1L, 10_000L - ordinal)),
                    ordinal,
                    9,
                ),
            )
        }
        val target = values[60].item
        val anchors = CopyOnWriteArrayList<AlbumLandingAnchor>()
        var recreation by mutableIntStateOf(0)
        compose.setContent {
            key(recreation) {
                val items = remember { flowOf(PagingData.from(values)) }.collectAsLazyPagingItems()
                MjGalleryTheme {
                    AlbumsScreen(
                        AlbumsScreenState.Content(
                            FULL,
                            values.size,
                            identity,
                            AlbumLandingAnchor(target.summary.id, 60, -24, identity),
                            false,
                        ),
                        items,
                        identity,
                        EMPTY_PREVIEW,
                        {},
                        {},
                        {},
                        {},
                        anchors::add,
                        emptyList(),
                    )
                }
            }
        }

        compose.waitUntil(5_000) { anchors.any { it.album == target.summary.id } }
        compose.runOnIdle {
            assertTrue(anchors.all { it.album == target.summary.id })
            assertTrue(anchors.last().pixelOffset != 0)
            anchors.clear()
            recreation++
        }
        compose.waitUntil(5_000) { anchors.any { it.album == target.summary.id } }
        compose.runOnIdle { assertTrue(anchors.all { it.album == target.summary.id }) }
    }

    @Test
    fun resolvedMissingNeighborIsMeasuredBeforeDetailAnchorPublication() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(8, 10, album, "UTC")
        val values = (0 until 90).map { ordinal ->
            AlbumMediaPagingItem(
                identity,
                pageItem(
                    ordinal + 1L,
                    100_000L - ordinal,
                    ordinal,
                    0,
                    ordinal == 0,
                    10,
                ),
            )
        }
        val resolvedNeighbor = values[60].item
        val anchors = CopyOnWriteArrayList<AlbumMediaAnchor>()
        compose.setContent {
            val items = remember { flowOf(PagingData.from(values)) }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumDetailScreen(
                    album,
                    AlbumDetailScreenState.Content(
                        album,
                        FULL,
                        values.size,
                        identity,
                        AlbumMediaAnchor(resolvedNeighbor.position, 60, -18, identity),
                        AlbumDetailPlacement.RESTORED_MEDIA,
                        false,
                    ),
                    items,
                    identity,
                    EMPTY_PREVIEW,
                    {},
                    {},
                    {},
                    anchors::add,
                )
            }
        }

        compose.waitUntil(5_000) { anchors.isNotEmpty() }
        compose.runOnIdle {
            assertTrue(anchors.all { it.position.key == resolvedNeighbor.media.key })
            assertTrue(anchors.last().pixelOffset != 0)
        }
    }

    @Test
    fun arabicRtlFontTwoCardAndBackOperateByKeyboardWithMergedSemantics() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ar"))
            fontScale = 2f
        }
        val arabicContext = context.createConfigurationContext(configuration)
        val identity = AlbumCatalogIdentity(9, 11)
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val catalog = AlbumCatalogPagingItem(
            identity,
            AlbumCatalogItem(AlbumSummary(album, 2, 2_000, false, tile(1, 2_000)), 0, 11),
        )
        val detailIdentity = AlbumContentIdentity(10, 11, album, "UTC")
        val media = pageItem(1, 2_000, 0, 0, true, 11)
        var detail by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides arabicContext,
                LocalConfiguration provides configuration,
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalDensity provides Density(context.resources.displayMetrics.density, 2f),
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(320.dp).height(640.dp)) {
                        if (!detail) {
                            val items = remember {
                                flowOf(PagingData.from(listOf(catalog)))
                            }.collectAsLazyPagingItems()
                            AlbumsScreen(
                                AlbumsScreenState.Content(
                                    FULL,
                                    1,
                                    identity,
                                    AlbumLandingAnchor(album, 0, 0, identity),
                                    false,
                                ),
                                items,
                                identity,
                                EMPTY_PREVIEW,
                                { detail = true },
                                {},
                                {},
                                {},
                                {},
                                emptyList(),
                            )
                        } else {
                            val items = remember {
                                flowOf(PagingData.from(listOf(AlbumMediaPagingItem(detailIdentity, media))))
                            }.collectAsLazyPagingItems()
                            AlbumDetailScreen(
                                album,
                                AlbumDetailScreenState.Content(
                                    album,
                                    FULL,
                                    1,
                                    detailIdentity,
                                    AlbumMediaAnchor(media.position, 0, 0, detailIdentity),
                                    AlbumDetailPlacement.START_GROUP_HEADER,
                                    false,
                                ),
                                items,
                                detailIdentity,
                                EMPTY_PREVIEW,
                                { detail = false },
                                {},
                                {},
                                {},
                            )
                        }
                    }
                }
            }
        }

        val card = compose.onNodeWithContentDescription("external_primary", substring = true)
            .assertIsDisplayed()
            .assertHasClickAction()
        focusWithTab(card)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
        val back = compose.onNodeWithContentDescription("الرجوع إلى الألبومات")
            .assertIsDisplayed()
            .assertHasClickAction()
        val backBounds = back.fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue(backBounds.center.x > rootBounds.center.x)
        assertTrue(backBounds.width >= 48f * context.resources.displayMetrics.density)
        focusWithTab(back)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithContentDescription("عنصران", substring = true).assertIsDisplayed()
    }

    private fun focusWithTab(node: SemanticsNodeInteraction) {
        repeat(8) {
            if (runCatching { node.assertIsFocused() }.isSuccess) return
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
            compose.waitForIdle()
        }
        node.assertIsFocused()
    }

    private fun pageItem(
        id: Long,
        instant: Long,
        ordinal: Int,
        day: Long,
        startsDay: Boolean,
        revision: Long,
    ): TimelinePageItem {
        val tile = tile(id, instant)
        return TimelinePageItem(
            tile,
            TimelinePosition(instant, instant / 1_000, tile.key),
            ordinal,
            revision,
            day,
            startsDay,
        )
    }

    private fun tile(id: Long, instant: Long): MediaTile = MediaTile(
        key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        displayName = "$id.jpg",
        mimeType = "image/jpeg",
        width = 10,
        height = 10,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = instant / 1_000,
        generationModified = 1,
        size = 1,
    )

    private class ControlledPagingFactory<T : Any>(
        private val values: List<T>,
        initiallyFailing: Boolean,
    ) {
        val fail = AtomicBoolean(initiallyFailing)
        val sources = CopyOnWriteArrayList<ControlledPagingSource<T>>()

        fun pages() = Pager(PagingConfig(pageSize = 60, initialLoadSize = 60)) {
            ControlledPagingSource(values, fail).also(sources::add)
        }.flow

        fun loadCount() = sources.sumOf { it.loads.get() }
    }

    private class ControlledPagingSource<T : Any>(
        private val values: List<T>,
        private val fail: AtomicBoolean,
    ) : PagingSource<Int, T>() {
        val loads = AtomicInteger()

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> {
            loads.incrementAndGet()
            return if (fail.get()) LoadResult.Error(IllegalStateException("controlled"))
            else LoadResult.Page(values, null, null)
        }

        override fun getRefreshKey(state: PagingState<Int, T>): Int? = null
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, _ -> }
    }
}
