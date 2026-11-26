package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumSummary
import java.util.Locale
import java.io.File
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import com.mudlej.mjgallery.design.MJ_LARGE_HEADER_TAG

@RunWith(Parameterized::class)
@OptIn(ExperimentalTestApi::class)
class BrowseRefreshOverlayTest(private val arabicExpanded: Boolean) {
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor = 0f
    })

    @Test
    fun cachedAlbumStaysUsableAndStationaryUnderLocalizedReducedMotionGlow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val locale = Locale.forLanguageTag(if (arabicExpanded) "ar" else "en")
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val localized = context.createConfigurationContext(configuration)
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumCatalogIdentity(1, 1)
        val tile = MediaTile(
            requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()),
            "photo.jpg", "image/jpeg", 10, 10, 0, 1_000, 1, 1, 1,
        )
        val cached = AlbumsScreenState.Content(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 1, identity,
            AlbumLandingAnchor(album, 0, 0, identity), false,
        )
        var state by mutableStateOf<AlbumsScreenState>(cached)
        val opened = mutableListOf<AlbumId>()
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides configuration,
                LocalLayoutDirection provides if (arabicExpanded) LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalDensity provides Density(1f, if (arabicExpanded) 2f else 1f),
            ) {
                MjGalleryTheme {
                    val items = remember {
                        flowOf(PagingData.from(listOf(AlbumCatalogPagingItem(identity,
                            AlbumCatalogItem(AlbumSummary(album, 1, 1_000, false, tile), 0, 1),
                        ))))
                    }.collectAsLazyPagingItems()
                    Box(Modifier.width(if (arabicExpanded) 700.dp else 360.dp).height(700.dp)
                        .background(MaterialTheme.colorScheme.surface)) {
                        AlbumsScreen(
                            state, items, identity,
                            TimelinePreview { _, _, _, _, modifier ->
                                Box(modifier.background(MaterialTheme.colorScheme.secondaryContainer))
                            },
                            opened::add, {}, {}, {}, {}, emptyList(),
                        )
                    }
                }
            }
        }
        val grid = compose.onNodeWithTag("albums-grid").assertIsDisplayed()
        val beforeBounds = grid.fetchSemanticsNode().boundsInRoot
        val bodyTop = compose.onNodeWithTag(MJ_LARGE_HEADER_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val beforePixels = grid.captureToImage().toPixelMap()
        compose.onNodeWithTag("browse-refresh-glow").assertDoesNotExist()

        compose.runOnIdle { state = cached.copy(refreshing = true) }
        val glow = compose.onNodeWithTag("browse-refresh-glow").assertIsDisplayed()
        glow.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
        ))
        glow.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ContentDescription,
            listOf(localized.getString(R.string.browse_library_refreshing)),
        ))
        assertEquals(beforeBounds, grid.fetchSemanticsNode().boundsInRoot)
        val glowBounds = glow.fetchSemanticsNode().boundsInRoot
        assertEquals(bodyTop, glowBounds.top)
        assertTrue(glowBounds.height <= 8f)
        val pixels = glow.captureToImage().toPixelMap()
        assertNotEquals(beforePixels[beforePixels.width / 2, 0], pixels[pixels.width / 2, 0])
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { directory ->
            val output = File(directory).apply { mkdirs() }
                .resolve("warm-refresh-glow-${locale.language}.png")
            output.outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.onNodeWithText("Trips", substring = true).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(album), opened)
            state = cached.copy(refreshFailed = true)
        }
        compose.onNodeWithTag("browse-refresh-glow").assertDoesNotExist()
        val notice = compose.onNodeWithText(localized.getString(R.string.browse_saved_refresh_failed))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val failedBounds = grid.fetchSemanticsNode().boundsInRoot
        assertEquals(beforeBounds.copy(top = failedBounds.top), failedBounds)
        assertTrue(failedBounds.top >= notice.bottom && notice.top >= bodyTop)
        compose.onNodeWithText("Trips", substring = true).assertIsDisplayed()

        compose.runOnIdle {
            state = AlbumsScreenState.PermissionRequired(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
        }
        compose.onNodeWithTag("browse-refresh-glow").assertDoesNotExist()
        compose.onNodeWithText("Trips", substring = true).assertDoesNotExist()

        compose.runOnIdle { state = AlbumsScreenState.Opening }
        compose.onNodeWithText(localized.getString(com.mudlej.mjgallery.design.R.string.design_loading_title))
            .assertDoesNotExist()
        compose.onNodeWithTag("browse-refresh-glow").assertDoesNotExist()
        compose.onNodeWithText(localized.getString(R.string.browse_title_albums)).assertIsDisplayed()
        compose.onNodeWithText("Trips", substring = true).assertDoesNotExist()
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "arabicExpanded={0}")
        fun profiles() = listOf(arrayOf(false), arrayOf(true))
    }
}
