package com.mudlej.mjgallery.feature.editor

import androidx.compose.ui.test.onAllNodesWithTag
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.EditDetail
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

    private fun recipe() = checkNotNull(model.state.value.recipe)

    private fun shownValue() = withoutBidiControls(compose.onNodeWithTag("editor-detail-value", useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    @Test fun theDetailPartHoldsTheFiveAdjustmentsAndGrainKeepsItsSeed() {
        show()
        compose.onNode(hasText("Adjust") and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
        compose.onNodeWithTag("editor-adjust-part-detail").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-detail-SHARPNESS").assertIsSelected()
        listOf("Sharpness", "Clarity", "Denoise").forEach { compose.onAllNodesWithText(it).assertCountEquals(1) }
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("editor-detail-SHARPNESS", "editor-detail-GRAIN").forEach {
            val touch = compose.onNodeWithTag(it).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$it $touch", touch.width >= target && touch.height >= target)
        }
        slider("SHARPNESS").performSemanticsAction(SemanticsActions.SetProgress) { it(35f) }
        compose.waitForIdle()
        assertEquals(35, recipe().detail.sharpness)
        slider("SHARPNESS").performSemanticsAction(SemanticsActions.SetProgress) { it(34f) }
        compose.waitForIdle()
        assertEquals(34, recipe().detail.sharpness)
        assertEquals("34", shownValue())
        compose.onNodeWithTag("editor-detail-CLARITY").performScrollTo().performClick()
        slider("CLARITY").performSemanticsAction(SemanticsActions.SetProgress) { it(-50f) }
        compose.waitForIdle()
        assertEquals(-50, recipe().detail.clarity)
        assertEquals("−50", shownValue())
        compose.onNodeWithTag("editor-detail-NOISE").performScrollTo().performClick()
        slider("NOISE").performSemanticsAction(SemanticsActions.SetProgress) { it(60f) }
        compose.waitForIdle()
        assertEquals(EditDetail(34, -50, 60), recipe().detail)
        compose.onNodeWithTag("editor-detail-reset").performClick()
        compose.waitForIdle()
        assertEquals(0, recipe().detail.noiseReduction)
        compose.onNodeWithTag("editor-detail-VIGNETTE").performScrollTo().performClick()
        slider("VIGNETTE").performSemanticsAction(SemanticsActions.SetProgress) { it(-40f) }
        compose.waitForIdle()
        assertEquals(-40, finish().vignette)
        assertEquals("−40", shownValue())
        compose.onNodeWithTag("editor-detail-GRAIN").performScrollTo().performClick()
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
        assertEquals(EditDetail(34, -50, 0), recipe().detail)
    }

    @Test fun theDetailValueUsesTheReadersDigitsInArabic() {
        show(arabic = true)
        compose.onNode(hasText("ضبط") and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
        compose.onNodeWithTag("editor-adjust-part-detail").assert(hasContentDescription("التفاصيل")).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-detail-SHARPNESS").assertIsSelected()
        slider("SHARPNESS").assert(hasContentDescription("الحدّة")).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.waitForIdle()
        assertEquals(1, recipe().detail.sharpness)
        assertEquals(java.text.NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar")).format(1), shownValue())
    }

    @Test fun zoomButtonsAndPinchWorkInEveryTabAndInArabic() {
        show(arabic = true)
        val zoomIn = compose.onNode(hasContentDescription("تكبير") and hasTestTag("editor-zoom-in"))
        compose.onAllNodesWithTag("editor-zoom-in").assertCountEquals(0)
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-out").assertIsNotEnabled()
        compose.onNodeWithTag("editor-zoom-fit").assertIsNotEnabled()
        zoomIn.assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-out").assertIsEnabled()
        compose.onNodeWithTag("editor-zoom-fit").assertIsEnabled()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("editor-crop-more").assertIsDisplayed()
        compose.onNodeWithTag("editor-zoom-fit").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-fit").assertIsNotEnabled()
        compose.onNode(hasText("ضبط") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-preview").performTouchInput {
            pinch(center - Offset(40f, 0f), center - Offset(200f, 0f), center + Offset(40f, 0f), center + Offset(200f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-fit").assertIsEnabled()
        compose.onNodeWithTag("editor-zoom-out").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-in").assertIsEnabled()
        compose.onNode(hasText("إخفاء") and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-zoom-in").assertCountEquals(1)
        zoomIn.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-zoom-out").assertIsEnabled()
        compose.onNodeWithTag("editor-zoom-fit").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-zoom-out").assertCountEquals(0)
        compose.onAllNodesWithTag("editor-zoom-in").assertCountEquals(1)
        compose.onNode(hasText("اقتصاص") and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-zoom-in").assertCountEquals(1)
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-zoom-in").assertCountEquals(0)
    }
}
