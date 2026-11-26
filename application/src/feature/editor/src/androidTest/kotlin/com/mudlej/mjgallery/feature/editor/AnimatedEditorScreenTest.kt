package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AnimatedEditorScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: AnimatedEditorViewModel
    private lateinit var engine: DeviceAnimatedEngine

    private fun show(arabic: Boolean = false, warnings: Set<EditWarning> = emptySet(), failure: AnimatedFailure? = null,
        fontScale: Float? = null) {
        engine = DeviceAnimatedEngine(warnings, failure)
        model = AnimatedEditorViewModel(SavedStateHandle(), engine, DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(deviceGifTile()) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                    Box((if (fontScale != null) Modifier.width(320.dp) else Modifier.fillMaxSize()).testTag("window")) {
                        if (arabic) Arabic { AnimatedEditorRoute(model) {} } else AnimatedEditorRoute(model) {}
                    }
                }
            }
        }
        compose.waitUntil(5_000) { model.state.value.load != AnimatedLoad.Loading }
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

    private fun state(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription])

    private fun tab(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools")))

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun left(tag: String) = bounds(tag).left

    private fun trim() = checkNotNull(model.state.value.trim)

    @Test fun theScreenOffersTrimAloneWithTheFrameAndItsPosition() {
        show()
        tab("Trim").assertIsDisplayed()
        compose.onAllNodes(hasAnyAncestor(hasTestTag("editor-tools")) and hasText("Crop")).assertCountEquals(0)
        compose.onNodeWithTag("editor-animated-frame", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("editor-play").assertIsDisplayed()
        compose.onNodeWithTag("editor-trim-start-slider").assertIsDisplayed()
        compose.onNode(hasContentDescription("Animated image preview")).assertIsDisplayed()
        assertEquals("Frame 1 of 6", state("editor-preview"))
        assertEquals("0:00.550", state("editor-trim-end"))
        compose.onNodeWithTag("editor-save").assertIsNotEnabled()
        compose.onNodeWithTag("editor-trim-split").assertDoesNotExist()
        compose.onNodeWithTag("editor-part-count", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun theStepButtonsMoveByOneShownFrameAndTheFramePositionIsSpoken() {
        show()
        compose.onNode(hasContentDescription("Move start forward one frame")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(100L, trim().startMs)
        assertEquals("0:00.100", state("editor-trim-start"))
        assertEquals("Frame 2 of 6", state("editor-preview"))
        compose.onNode(hasContentDescription("Move start forward one frame")).performClick()
        compose.waitForIdle()
        assertEquals(150L, trim().startMs)
        assertEquals("Frame 4 of 6", state("editor-preview"))
        compose.onNodeWithTag("editor-trim-end").performClick()
        compose.onNode(hasContentDescription("Move end back one frame")).performClick()
        compose.waitForIdle()
        assertEquals(450L, trim().endMs)
        assertEquals("Frame 5 of 6", state("editor-preview"))
        compose.onNode(hasContentDescription("Move end back one frame")).performClick()
        compose.waitForIdle()
        assertEquals("two shown frames stay", 450L, trim().endMs)
        compose.onNodeWithTag("editor-save").assertIsEnabled()
        assertEquals(listOf(100L, 150L, 350L), engine.session.seeks.toList())
    }

    @Test fun inArabicTheTrimControlsStayLeftToRight() {
        show(arabic = true)
        tab("قصّ المدة").assertIsDisplayed()
        assertTrue("start before end", left("editor-trim-start") < left("editor-trim-end"))
        assertTrue("back before forward", left("editor-trim-back") < left("editor-trim-forward"))
        assertTrue("position after forward", left("editor-trim-forward") < left("editor-trim-playhead"))
        compose.onNodeWithTag("editor-timeline").performScrollTo()
        assertTrue("start handle left of end handle", left("editor-trim-start-slider") < left("editor-trim-end-slider"))
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(200f) }
        compose.waitForIdle()
        assertEquals(200L, trim().startMs)
    }

    @Test fun everyTrimControlIsLabelledWithA48DpTarget() {
        show()
        compose.onNodeWithTag("editor-timeline").performScrollTo()
        val minimum = with(compose.density) { 48.dp.toPx() }
        listOf(hasContentDescription("Start handle"), hasContentDescription("End handle"), hasContentDescription("Move start back one frame"),
            hasContentDescription("Move start forward one frame"), hasContentDescription("Set start to the current position"),
            hasTestTag("editor-play"), hasTestTag("editor-trim-play")).forEach { matcher ->
            val bounds = compose.onNode(matcher and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick).or(matcher and
                SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$matcher is ${bounds.width}×${bounds.height}", bounds.width >= minimum - 1 && bounds.height >= minimum - 1)
        }
    }

    @Test fun saveOpensTheSheetWithTheNamedLossesAndThreeActionsNoneSelected() {
        show(warnings = setOf(EditWarning.COLOURS_REDUCED, EditWarning.EXTRA_BLOCKS_NOT_KEPT))
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        compose.onNodeWithTag("editor-save").assertIsEnabled().performClick()
        compose.waitForIdle()
        listOf("Save as copy", "Replace original", "Cancel").forEach {
            compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertIsDisplayed()
        }
        compose.onNodeWithText("Some frames need more colours than one GIF frame can hold, so their colours are reduced slightly.")
            .assertIsDisplayed()
        compose.onNodeWithText("Comments, text and app data stored in this GIF are not kept.").assertIsDisplayed()
        compose.onAllNodes(hasTestTag("editor-save-copy-detail")).assertCountEquals(0)
        compose.onAllNodesWithText("Overwrites the original", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("editor-replace").assertIsEnabled()
        compose.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertCountEquals(0)
        compose.onNodeWithTag("editor-remove-metadata")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithTag("editor-commit-cancel").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("editor-commit-sheet")).assertCountEquals(0)
    }

    @Test fun aRefusedFileSaysWhyAndOffersOnlyClose() {
        show(failure = AnimatedFailure.TOO_LARGE)
        compose.onNodeWithText("This GIF is too large to trim. MJ Gallery trims GIFs up to 32 MB and about 2 megapixels per frame.")
            .assertIsDisplayed()
        compose.onNode(hasContentDescription("Close editor")).assertIsDisplayed()
        compose.onAllNodes(hasTestTag("editor-save")).assertCountEquals(0)
    }

    @Test fun theSaveButtonsShareARowWhenBothFit() {
        show()
        openSaveSheet()
        val copy = bounds("editor-save-copy")
        val replace = bounds("editor-replace")
        assertTrue("copy $copy, replace $replace", kotlin.math.abs(copy.top - replace.top) < 1 && copy.right < replace.left)
        assertTrue("equal widths $copy $replace", kotlin.math.abs(copy.width - replace.width) < 2)
    }

    private fun openSaveSheet() {
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        compose.onNodeWithTag("editor-save").assertIsEnabled().performClick()
        compose.waitForIdle()
    }

    @Test fun atFontScaleTwoInANarrowWindowSaveStaysWhole() {
        show(fontScale = 2f)
        val window = bounds("window")
        val save = compose.onNodeWithTag("editor-save").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Save $save inside $window", save.right <= window.right + 1 && save.left >= window.left)
        val label = compose.onNode(hasText("Save") and hasAnyAncestor(hasTestTag("editor-save")), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("label $label inside $save", label.left >= save.left - 1 && label.right <= save.right + 1)
        compose.onNodeWithTag("editor-trim-start-slider").performScrollTo().assertIsDisplayed()
    }
}
