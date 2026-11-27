package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.ToneColor
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoEditorToneScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: VideoEditorViewModel
    private lateinit var engine: DeviceVideoEngine

    private fun show(arabic: Boolean = false) {
        engine = DeviceVideoEngine(deviceVideoSource())
        model = VideoEditorViewModel(SavedStateHandle(), engine, DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(deviceVideoTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) Arabic { VideoEditorRoute(model) {} } else VideoEditorRoute(model) {}
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready }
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

    private fun tab(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools")))

    private fun text(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    private fun partState(name: String) =
        compose.onNodeWithTag("editor-adjust-part-$name").fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun tone() = checkNotNull(model.state.value.recipe).tone

    private fun left(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    @Test fun lightAndColorPartsChangeThePreviewAndReset() {
        show()
        tab("Adjust").performScrollTo().performClick()
        compose.onNodeWithTag("editor-adjust-part-light").assert(hasContentDescription("Light")).assertIsSelected()
        compose.onAllNodesWithTag("editor-adjust-part-detail").assertCountEquals(0)
        assertEquals("", partState("light"))
        compose.onNodeWithTag("editor-tone-EXPOSURE").assertIsSelected()
        compose.onNodeWithTag("editor-tone-BRIGHTNESS").performClick()
        compose.onNodeWithTag("editor-tone-BRIGHTNESS-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
        compose.waitForIdle()
        assertEquals(ToneColor(brightness = 30), tone())
        assertEquals("+30", text("editor-tone-value"))
        assertEquals(ToneColor(brightness = 30), engine.session.tones.last())
        assertTrue(model.state.value.canSave)
        assertEquals("Changed", partState("light"))
        compose.onNodeWithTag("editor-adjust-part-color").assert(hasContentDescription("Color")).performClick()
        compose.onAllNodesWithTag("editor-tone-BRIGHTNESS").assertCountEquals(0)
        compose.onNodeWithTag("editor-tone-SATURATION").assertIsSelected()
        compose.onNodeWithTag("editor-tone-WARMTH").performClick()
        compose.onNodeWithTag("editor-tone-WARMTH-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(-45f) }
        compose.waitForIdle()
        assertEquals(ToneColor(brightness = 30, warmth = -45), tone())
        assertEquals("−45", text("editor-tone-value"))
        compose.onNodeWithTag("editor-tone-reset").performClick()
        compose.waitForIdle()
        assertEquals(ToneColor(brightness = 30), tone())
        assertEquals("", partState("color"))
        compose.onNodeWithTag("editor-tone-WARMTH").assertIsSelected()
        compose.onNodeWithTag("editor-adjust-part-light").performClick()
        compose.onNodeWithTag("editor-tone-BRIGHTNESS").assertIsSelected()
        tab("Trim").performScrollTo().performClick()
        tab("Adjust").performScrollTo().performClick()
        compose.onNodeWithTag("editor-adjust-part-light").assertIsSelected()
        compose.onNodeWithTag("editor-tone-BRIGHTNESS").assertIsSelected()
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("light", "color").forEach { name ->
            val bounds = compose.onNodeWithTag("editor-adjust-part-$name").fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$name $bounds", bounds.width >= target && bounds.height >= target)
        }
        model.undo()
        compose.waitForIdle()
        assertEquals(ToneColor(brightness = 30, warmth = -45), tone())
        assertEquals(ToneColor(brightness = 30, warmth = -45), engine.session.tones.last())
    }

    @Test fun inArabicTheTabsAndValuesAreArabicAndThePanelMirrors() {
        show(arabic = true)
        tab("ضبط").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("editor-adjust-part-light").assert(hasContentDescription("الإضاءة"))
        assertTrue("the switch starts on the right in Arabic", left("editor-adjust-part-light") > left("editor-adjust-part-color"))
        compose.onNodeWithTag("editor-adjust-part-color").assert(hasContentDescription("الألوان")).performClick()
        compose.onNodeWithTag("editor-tone-WARMTH").performClick()
        compose.onNodeWithTag("editor-tone-WARMTH-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        compose.waitForIdle()
        assertEquals(ToneColor(warmth = 25), tone())
        assertEquals("+" + NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar")).format(25), text("editor-tone-value"))
        assertTrue("the value is on the start side, the right in Arabic", left("editor-tone-value") > left("editor-tone-WARMTH-slider"))
        val description = compose.onNodeWithTag("editor-tone-WARMTH-slider").fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].single()
        assertEquals("الدفء", description)
    }
}
