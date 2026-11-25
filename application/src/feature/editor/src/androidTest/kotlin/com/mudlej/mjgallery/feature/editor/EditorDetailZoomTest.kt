package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorDetailZoomTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel

    private fun show(arabic: Boolean = false) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(deviceTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) Arabic { EditorRoute(model) {} } else EditorRoute(model) {}
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready && model.preview.value != null }
        compose.waitForIdle()
    }

    @Composable
    private fun Arabic(content: @Composable () -> Unit) {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ar")) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration,
            LocalResources provides context.resources, LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalActivityResultRegistryOwner provides compose.activity,
            LocalOnBackPressedDispatcherOwner provides compose.activity, content = content)
    }

    private fun finish() = checkNotNull(model.state.value.recipe).finish

    private fun slider(name: String) = compose.onNodeWithTag("editor-detail-$name-slider")

    @Test fun theDetailTabHoldsVignetteAndGrainOnlyAndGrainKeepsItsSeed() {
        show()
        compose.onNode(hasText("Detail") and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-detail-VIGNETTE").assertIsSelected()
        compose.onNodeWithTag("editor-detail-GRAIN").assertIsDisplayed()
        listOf("Sharpness", "Clarity", "Noise reduction").forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }
        slider("VIGNETTE").performSemanticsAction(SemanticsActions.SetProgress) { it(-40f) }
        compose.waitForIdle()
        assertEquals(-40, finish().vignette)
        assertEquals("−40", withoutBidiControls(compose.onNodeWithTag("editor-detail-value", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString("")))
        compose.onNodeWithTag("editor-detail-GRAIN").performClick()
        slider("GRAIN").performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
        compose.waitForIdle()
        val seed = finish().grainSeed
        assertEquals(30, finish().grain)
        assertNotEquals(0L, seed)
        compose.onNodeWithTag("editor-detail-reset").performClick()
        slider("GRAIN").performSemanticsAction(SemanticsActions.SetProgress) { it(55f) }
        compose.waitForIdle()
        assertEquals(55 to seed, finish().grain to finish().grainSeed)
        assertTrue(model.state.value.changed)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(0, finish().grain)
    }

    @Test fun zoomButtonsAndPinchWorkInEveryTabAndInArabic() {
        show(arabic = true)
        val zoomIn = compose.onNode(hasContentDescription("تكبير") and hasTestTag("editor-zoom-in"))
        compose.onNodeWithTag("editor-zoom-out").assertIsNotEnabled()
        compose.onNodeWithTag("editor-zoom-fit").assertIsNotEnabled()
        zoomIn.assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-out").assertIsEnabled()
        compose.onNodeWithTag("editor-zoom-fit").assertIsEnabled()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("editor-horizontal").assertIsDisplayed()
        compose.onNodeWithTag("editor-zoom-fit").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-fit").assertIsNotEnabled()
        compose.onNode(hasText("الإضاءة") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-preview").performTouchInput {
            pinch(center - Offset(40f, 0f), center - Offset(200f, 0f), center + Offset(40f, 0f), center + Offset(200f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-fit").assertIsEnabled()
        compose.onNodeWithTag("editor-zoom-out").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-in").assertIsEnabled()
    }
}
