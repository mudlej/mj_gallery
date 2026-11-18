package com.mudlej.mjgallery.feature.memories

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MemoryAlbumChoice
import com.mudlej.mjgallery.media.PreviewRenderer
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryAlbumsSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eachAlbumIsOneCheckboxRowThatTogglesAndResetFollowsTheSuggestedSet() {
        val toggles = mutableListOf<Pair<AlbumId, Boolean>>()
        var resets = 0
        var state by mutableStateOf<MemorySourcesState>(MemorySourcesState.Ready(DEFAULTS))
        compose.setContent {
            Localized("en-US", LayoutDirection.Ltr) {
                MemoryAlbumsContent(state, RENDERER, onToggle = { album, included -> toggles += album to included }, onReset = { resets++ })
            }
        }

        compose.onNodeWithText("Albums in Memories").assertIsDisplayed()
        compose.onNodeWithText("Memories use these albums.").assertIsDisplayed()
        val camera = compose.onNode(hasText("Camera") and hasClickAction())
        camera.assert(hasText("⁦DCIM/Camera⁩")).assert(hasText("10 items"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertHeightIsAtLeast(56.dp)
        val travel = compose.onNode(hasText("Travel") and hasClickAction())
        travel.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)).assert(hasText("1 item"))
        val reset = compose.onNodeWithText("Reset to Camera and Screenshots")
        reset.assertIsNotEnabled()

        travel.performClick()
        camera.performClick()
        compose.runOnIdle { assertEquals(listOf(TRAVEL to true, CAMERA to false), toggles) }

        state = MemorySourcesState.Ready(listOf(CAMERA_CHOICE, TRAVEL_CHOICE.copy(included = true)))
        reset.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, resets) }
    }

    @Test
    fun arabicRowsUseArabicTextAndPlurals() {
        compose.setContent {
            Localized("ar", LayoutDirection.Rtl) { MemoryAlbumsContent(MemorySourcesState.Ready(DEFAULTS), RENDERER, { _, _ -> }, {}) }
        }

        compose.onNodeWithText("الألبومات في الذكريات").assertIsDisplayed()
        compose.onNode(hasText("Travel", substring = true) and hasClickAction()).assert(hasText("عنصر واحد"))
        compose.onNodeWithText("إعادة التعيين إلى الكاميرا ولقطات الشاشة").assertIsNotEnabled()
    }

    @Test
    fun loadingAndUnavailableAreSaid() {
        var state by mutableStateOf<MemorySourcesState>(MemorySourcesState.Loading)
        compose.setContent { Localized("en-US", LayoutDirection.Ltr) { MemoryAlbumsContent(state, RENDERER, { _, _ -> }, {}) } }

        compose.onNodeWithText("Loading albums.").assertIsDisplayed()
        state = MemorySourcesState.Unavailable
        compose.onNodeWithText("Albums are unavailable.").assertIsDisplayed()
    }

    @Composable
    private fun Localized(languageTag: String, direction: LayoutDirection, content: @Composable () -> Unit) {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(languageTag)) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(
            LocalContext provides context,
            LocalConfiguration provides configuration,
            LocalLayoutDirection provides direction,
        ) { MjGalleryTheme(content = content) }
    }

    private companion object {
        val RENDERER = PreviewRenderer { _, modifier -> Box(modifier) }
        val CAMERA = AlbumId("external_primary", "DCIM/Camera/")
        val TRAVEL = AlbumId("external_primary", "Pictures/Travel/")
        val CAMERA_CHOICE = MemoryAlbumChoice(CAMERA, 10, tile(1), included = true, suggested = true)
        val TRAVEL_CHOICE = MemoryAlbumChoice(TRAVEL, 1, null, included = false, suggested = false)
        val DEFAULTS = listOf(CAMERA_CHOICE, TRAVEL_CHOICE)

        fun tile(id: Long) = MediaTile(
            requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
            "$id.jpg", "image/jpeg", 4000, 3000, 0, 0, 0, 1, 1,
        )
    }
}
