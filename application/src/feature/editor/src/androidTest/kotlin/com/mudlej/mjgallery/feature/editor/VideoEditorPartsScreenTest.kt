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
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoRange
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoEditorPartsScreenTest {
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

    private fun text(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    private fun state(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription])

    private fun left(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    private fun at(ms: Long) {
        compose.runOnIdle { model.scrub(ms) }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun splitThenRemoveTheMiddlePartAndUndoBringsItBack() {
        show()
        compose.onNodeWithTag("editor-trim-split").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("editor-part-count", useUnmergedTree = true).assertDoesNotExist()
        at(2_000)
        compose.onNodeWithTag("editor-trim-split").assertIsEnabled()
        click("editor-trim-split")
        assertEquals("Part 1 of 2", text("editor-part-count"))
        assertEquals("0:02.000", state("editor-trim-end"))
        compose.onNodeWithTag("editor-part-previous").assertIsNotEnabled()
        click("editor-part-next")
        assertEquals("Part 2 of 2", text("editor-part-count"))
        assertEquals("0:02.000", state("editor-trim-start"))
        at(5_000)
        click("editor-trim-split")
        assertEquals("Part 2 of 3", text("editor-part-count"))
        assertEquals("Length 0:10.000", text("editor-trim-length"))
        compose.onNodeWithTag("editor-save").assertIsNotEnabled()
        click("editor-part-remove")
        assertEquals("Part 2 of 2", text("editor-part-count"))
        assertEquals("Length 0:07.000", text("editor-trim-length"))
        assertEquals("0:05.000", state("editor-trim-start"))
        compose.onNodeWithTag("editor-save").assertIsEnabled()
        compose.runOnIdle {
            assertEquals(VideoEdit(listOf(VideoRange(0, 2_000), VideoRange(5_000, 10_000))), model.state.value.trim)
        }
        compose.onNode(hasContentDescription("Undo")).performClick()
        compose.waitForIdle()
        assertEquals("Part 2 of 3", text("editor-part-count"))
        assertEquals("0:02.000", state("editor-trim-start"))
        click("editor-part-remove")
        click("editor-part-remove")
        assertEquals("Part 1 of 1", text("editor-part-count"))
        compose.onNodeWithTag("editor-part-remove").assertIsNotEnabled()
    }

    @Test fun tappingThePartOnTheStripChoosesIt() {
        show()
        at(4_000)
        click("editor-trim-split")
        assertEquals("Part 1 of 2", text("editor-part-count"))
        compose.runOnIdle { model.choosePartAt(7_000) }
        compose.waitForIdle()
        assertEquals("Part 2 of 2", text("editor-part-count"))
        assertEquals("0:04.000", state("editor-trim-start"))
    }

    @Test fun inArabicLabelsTranslateAndTheTimeControlsStayLeftToRight() {
        show(arabic = true)
        at(3_000)
        click("editor-trim-split")
        val arabic = java.text.NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar"))
        assertEquals("الجزء ${arabic.format(1)} من ${arabic.format(2)}", text("editor-part-count"))
        compose.onNode(hasContentDescription("تقسيم عند المؤشر")).assertIsDisplayed()
        compose.onNode(hasContentDescription("الجزء التالي")).assertIsDisplayed()
        assertTrue("previous before next", left("editor-part-previous") < left("editor-part-next"))
        assertTrue("start before end", left("editor-trim-start") < left("editor-trim-end"))
        assertTrue("count before remove", left("editor-part-previous") < left("editor-part-remove"))
    }

    @Test fun everyPartControlIsLabelledWithA48DpTarget() {
        show()
        at(3_000)
        click("editor-trim-split")
        val minimum = with(compose.density) { 48.dp.toPx() }
        listOf(hasContentDescription("Split at playhead"), hasContentDescription("Previous part"), hasContentDescription("Next part"),
            hasTestTag("editor-part-remove")).forEach { matcher ->
            val bounds = compose.onNode(matcher and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performScrollTo()
                .fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$matcher is ${bounds.width}×${bounds.height}", bounds.width >= minimum - 1 && bounds.height >= minimum - 1)
        }
    }
}
