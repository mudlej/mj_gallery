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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.EditWarning
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel

    private fun show(source: com.mudlej.mjgallery.media.edit.StillSource = deviceSource(), arabic: Boolean = false,
        coordinator: DeviceCoordinator = DeviceCoordinator()) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(source), coordinator, DeviceMutations)
        compose.runOnIdle { model.open(deviceTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) Arabic { EditorRoute(model) {} } else EditorRoute(model) {}
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready && model.preview.value != null }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-crop-mode-FRAME").performClick()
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

    private fun thumb(label: String) = compose.onNode(hasContentDescription(label) and
        SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))

    private fun progress(label: String) = thumb(label).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test fun theScreenOffersTheThreeTools() {
        show()
        listOf("Crop", "Adjust").forEach { compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("editor-tools"))).assertIsDisplayed() }
        listOf("Light", "Colour", "Color", "Detail").forEach {
            compose.onAllNodes(hasText(it) and hasAnyAncestor(hasTestTag("editor-tools"))).assertCountEquals(0)
        }
        compose.onNodeWithTag("editor-horizontal").assertIsDisplayed()
        compose.onNode(hasText("Adjust") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        listOf("Light", "Color", "Detail").forEach { compose.onNode(hasContentDescription(it) and hasAnyAncestor(hasTestTag("editor-adjust-parts"))).assertIsDisplayed() }
        compose.onNodeWithTag("editor-tone-EXPOSURE-slider").assertIsDisplayed()
        compose.onNodeWithText("Black point").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("editor-adjust-part-color").performClick()
        listOf("Saturation", "Vibrance", "Warmth", "Tint").forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
    }

    private fun tapHorizontalRuler(value: Int, leftName: String, rightName: String) {
        val crop = model.state.value.displayCrop!!
        fun centre(name: String) = thumb(name).fetchSemanticsNode().let { it.positionInRoot.x + it.size.width / 2f }
        val left = centre(leftName)
        val scale = (centre(rightName) - left) / (crop.right - crop.left)
        val ruler = compose.onNodeWithTag("editor-horizontal")
        val origin = ruler.fetchSemanticsNode().positionInRoot.x
        ruler.performTouchInput { click(androidx.compose.ui.geometry.Offset(left + (value - crop.left) * scale - origin, height / 2f)) }
        compose.waitForIdle()
    }

    private fun crop() = model.state.value.displayCrop!!

    @Test fun theRulersAndTheStepButtonsMoveTheCropByExactPixels() {
        show()
        assertEquals("400 × 300", text("editor-crop-size"))
        thumb("Left edge").performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        compose.waitForIdle()
        assertEquals("280 × 300", text("editor-crop-size"))
        compose.onNodeWithTag("editor-edge-LEFT").assertIsSelected()
        compose.onNode(hasContentDescription("Left edge plus 1 pixel")).performClick()
        compose.waitForIdle()
        assertEquals(121, crop().left)
        compose.onNodeWithTag("editor-edge-RIGHT").performClick()
        compose.onNode(hasContentDescription("Right edge minus 1 pixel")).performClick()
        compose.onNode(hasContentDescription("Right edge minus 1 pixel")).performClick()
        compose.waitForIdle()
        assertEquals("277 × 300", text("editor-crop-size"))
        compose.onNodeWithTag("editor-edge-BOTTOM").performClick()
        compose.onNode(hasContentDescription("Bottom edge minus 1 pixel")).performClick()
        compose.waitForIdle()
        thumb("Left edge").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "121 pixels"))
        thumb("Bottom edge").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "299 pixels"))
        compose.onNodeWithTag("editor-edge-BOTTOM").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "299 pixels"))
        compose.runOnIdle { assertEquals(com.mudlej.mjgallery.media.edit.EditCrop(121, 0, 398, 299), model.state.value.recipe?.crop) }
        tapHorizontalRuler(360, "Left edge", "Right edge")
        assertTrue("right edge ${crop().right}", crop().right in 356..364)
        compose.onNodeWithTag("editor-edge-RIGHT").assertIsSelected()
        thumb("Top edge").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        assertEquals(40, crop().top)
        compose.onNodeWithTag("editor-edge-TOP").assertIsSelected()
    }

    @Test fun theRulerThumbsSitInLineWithTheCropEdges() {
        show()
        thumb("Left edge").performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        thumb("Top edge").performSemanticsAction(SemanticsActions.SetProgress) { it(60f) }
        compose.waitForIdle()
        fun node(name: String) = thumb(name).fetchSemanticsNode()
        val left = node("Left edge").let { it.positionInRoot.x + it.size.width / 2f }
        val right = node("Right edge").let { it.positionInRoot.x + it.size.width / 2f }
        val top = node("Top edge").let { it.positionInRoot.y + it.size.height / 2f }
        val bottom = node("Bottom edge").let { it.positionInRoot.y + it.size.height / 2f }
        assertEquals("one scale on both axes", (right - left) / 300f, (bottom - top) / 240f, 0.02f)
        assertTrue("the vertical ruler stands beside the image", node("Top edge").positionInRoot.x >= right - 1)
        assertTrue("the horizontal ruler lies under the image", node("Left edge").positionInRoot.y >= bottom - 1)
        assertTrue("the vertical thumbs are stacked", node("Top edge").positionInRoot.x == node("Bottom edge").positionInRoot.x)
    }

    @Test fun inArabicTheCropControlsStayLeftToRightWhileAdjustmentSlidersMirror() {
        show(arabic = true)
        fun left(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
        val leftThumb = thumb("الحافة اليسرى").fetchSemanticsNode().positionInRoot.x
        val rightThumb = thumb("الحافة اليمنى").fetchSemanticsNode().positionInRoot.x
        assertTrue("left thumb $leftThumb is left of right thumb $rightThumb", leftThumb < rightThumb)
        assertTrue("Left segment before Right segment", left("editor-edge-LEFT") < left("editor-edge-RIGHT"))
        assertTrue("minus before plus", left("editor-edge-minus") < left("editor-edge-plus"))
        tapHorizontalRuler(80, "الحافة اليسرى", "الحافة اليمنى")
        assertTrue("left edge ${crop().left}", crop().left in 76..84)
        compose.onNode(hasText("ضبط") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        compose.onNodeWithTag("editor-tone-EXPOSURE-slider").performTouchInput { click(centerLeft.copy(x = width * 0.2f)) }
        compose.waitForIdle()
        val exposure = model.state.value.recipe!!.tone.exposure
        assertTrue("mirrored exposure $exposure", exposure in 40..80)
    }

    @Test fun oneSliderServesTheChosenAdjustment() {
        show()
        compose.onNode(hasText("Adjust") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        compose.onNodeWithTag("editor-tone-EXPOSURE-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
        compose.onNodeWithTag("editor-tone-CONTRAST").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("editor-tone-EXPOSURE-slider")).assertCountEquals(0)
        compose.onNodeWithTag("editor-tone-CONTRAST-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(-12f) }
        compose.waitForIdle()
        compose.runOnIdle {
            val tone = model.state.value.recipe!!.tone
            assertEquals(30, tone.exposure)
            assertEquals(-12, tone.contrast)
        }
        assertEquals("−12", text("editor-tone-value"))
        compose.onNodeWithTag("editor-tone-EXPOSURE").assert(hasText("+30", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.RadioButton))
        compose.onNodeWithTag("editor-tone-reset").performClick()
        compose.runOnIdle { assertEquals(0, model.state.value.recipe!!.tone.contrast) }
        compose.onAllNodes(hasTestTag("editor-tone-reset")).assertCountEquals(0)
    }

    @Test fun saveOpensTheSheetWithThreeActionsAndNoneSelected() {
        show()
        compose.onNodeWithTag("editor-save").assertIsNotEnabled()
        compose.onNodeWithContentDescriptionText("Rotate left").performClick()
        compose.onNodeWithTag("editor-save").assertIsEnabled().performClick()
        compose.waitForIdle()
        listOf("Save as copy", "Replace original", "Cancel").forEach {
            compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertIsDisplayed()
        }
        compose.onNodeWithTag("editor-replace").assertIsEnabled()
        compose.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On) and
            hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertCountEquals(0)
        compose.onNodeWithTag("editor-commit-cancel").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("editor-commit-sheet")).assertCountEquals(0)
    }

    @Test fun replaceIsDisabledWithItsReasonAndWarningsAreSentences() {
        show(deviceSource(sameFormat = false, warnings = setOf(EditWarning.FORMAT_CONVERSION, EditWarning.LOCATION_NOT_READABLE)),
            coordinator = DeviceCoordinator(arrow.core.Either.Left(com.mudlej.mjgallery.library.EditCommitFailure.FOLDER_LOCKED)))
        compose.onNodeWithContentDescriptionText("Flip horizontal").performClick()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-replace").assertIsNotEnabled()
        compose.onNodeWithText("Replace original is not available because MJ Gallery cannot add a file to this item's folder.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This image is saved as JPEG because its format cannot be written.").assertIsDisplayed()
        compose.onNodeWithText("The saved location in this photo cannot be read, so it will not be kept.").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertIsDisplayed()
        compose.onNodeWithTag("editor-save-copy").assertIsEnabled()
    }

    @Test fun aConversionIsOfferedAsReplaceWithWhatItDoes() {
        show(deviceSource(sameFormat = false, warnings = setOf(EditWarning.FORMAT_CONVERSION)))
        compose.onNodeWithContentDescriptionText("Flip horizontal").performClick()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-replace").assertIsEnabled()
        val detail = text("editor-replace-detail")
        assertTrue(detail, detail == "Saves the edit as JPEG next to the original, then moves the original to Trash." ||
            detail.startsWith("Replace original first needs access to saved locations"))
    }

    @Test fun theRemoveMetadataSwitchStartsOffSaysWhatItDoesAndIsNotRemembered() {
        show()
        openSheet()
        val switch = compose.onNodeWithTag("editor-remove-metadata")
        switch.performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Metadata will be kept"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        compose.onNodeWithText("Remove metadata").assertIsDisplayed()
        compose.onNodeWithText("Removes location, dates and camera details. The saved item is dated now.").assertIsDisplayed()
        assertTrue(switch.fetchSemanticsNode().size.height >= with(compose.density) { 48.dp.roundToPx() })
        switch.performClick()
        compose.waitForIdle()
        switch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Metadata will be removed"))
        compose.runOnIdle { assertEquals(com.mudlej.mjgallery.domain.media.EditMetadataPolicy.REMOVE, model.state.value.metadata) }
        compose.onNodeWithTag("editor-commit-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-remove-metadata").performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }

    @Test fun theRemoveMetadataSwitchReadsAndAnnouncesItsStateInArabic() {
        show(arabic = true)
        openSheet("تدوير لليسار")
        val row = compose.onNodeWithTag("editor-remove-metadata").performScrollTo()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "ستبقى البيانات الوصفية"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithText("إزالة البيانات الوصفية", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("يزيل الموقع والتواريخ وتفاصيل الكاميرا. ويحمل العنصر المحفوظ تاريخ الحفظ.").assertIsDisplayed()
        row.performClick()
        compose.waitForIdle()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "ستُزال البيانات الوصفية"))
    }

    private fun openSheet(rotate: String = "Rotate left") {
        compose.onNodeWithContentDescriptionText(rotate).performClick()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
    }

    @Test fun undoRedoAndResetFollowTheHistory() {
        show()
        val undo = compose.onNode(hasContentDescription("Undo"))
        val redo = compose.onNode(hasContentDescription("Redo"))
        val reset = compose.onNode(hasContentDescription("Reset"))
        undo.assertIsNotEnabled(); redo.assertIsNotEnabled(); reset.assertIsNotEnabled()
        compose.onNodeWithContentDescriptionText("Rotate left").performClick()
        undo.assertIsEnabled(); redo.assertIsNotEnabled(); reset.assertIsEnabled()
        undo.performClick()
        undo.assertIsNotEnabled(); redo.assertIsEnabled(); reset.assertIsNotEnabled()
        redo.performClick()
        reset.performClick()
        undo.assertIsEnabled(); redo.assertIsNotEnabled(); reset.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(false, model.state.value.changed) }
    }

    @Test fun everyControlIsLabelledWithA48DpTarget() {
        show()
        assertTargets("crop")
        compose.onNode(hasText("Adjust") and hasAnyAncestor(hasTestTag("editor-tools"))).performClick()
        compose.onNodeWithTag("editor-tone-EXPOSURE-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
        assertTargets("light")
        compose.onNodeWithTag("editor-adjust-part-color").performClick()
        assertTargets("colour")
        compose.onNodeWithTag("editor-adjust-part-detail").performClick()
        assertTargets("detail")
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        assertTargets("sheet")
    }

    @Test fun backDuringAnExportCancelsIt() {
        show()
        compose.onNodeWithContentDescriptionText("Rotate left").performClick()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-save-copy").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-progress").assertIsDisplayed()
        compose.onNodeWithTag("editor-progress-value").assertIsDisplayed()
        compose.runOnIdle { assertEquals(42, (model.state.value.commit as EditorCommitStage.Exporting).percent) }
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(EditorCommitStage.None, model.state.value.commit) }
        compose.onAllNodes(hasTestTag("editor-progress")).assertCountEquals(0)
    }

    @Test fun atFontScaleTwoInANarrowWindowSaveStaysWholeAndResetMovesToTheMenu() {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(deviceTile()) }
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density, fontScale = 2f)) {
                MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(320.dp).testTag("narrow")) {
                        EditorRoute(model) {}
                    }
                }
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready }
        compose.onNodeWithContentDescriptionText("Rotate left").performScrollTo().performClick()
        val window = compose.onNodeWithTag("narrow").fetchSemanticsNode().boundsInRoot
        val save = compose.onNodeWithTag("editor-save").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Save $save inside $window", save.right <= window.right + 1 && save.left >= window.left)
        compose.onNode(hasText("Save", substring = false) and hasAnyAncestor(hasTestTag("editor-save")), useUnmergedTree = true)
            .assertIsDisplayed()
        compose.onAllNodes(hasContentDescription("Reset")).assertCountEquals(0)
        compose.onNode(hasContentDescription("More options")).performClick()
        compose.onNodeWithText("Reset").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(false, model.state.value.changed) }
    }

    private fun assertTargets(context: String) {
        compose.waitForIdle()
        val minimum = with(compose.density) { 48.0f * density }
        val sliderAcross = with(compose.density) { 44.0f * density }
        val interactive = compose.onAllNodes(SemanticsMatcher("interactive") { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null || node.config.getOrNull(SemanticsActions.SetProgress) != null
        }).fetchSemanticsNodes().filterNot { it.boundsInRoot.isEmpty }
        assertTrue("$context has controls", interactive.size >= 5)
        interactive.forEach { node ->
            val bounds = node.touchBoundsInRoot
            val label = node.label()
            assertTrue("$context: unlabelled control ${node.config}", label.isNotBlank())
            val shorter = if (node.config.getOrNull(SemanticsActions.SetProgress) != null) sliderAcross else minimum
            assertTrue("$context: '$label' is ${bounds.width}×${bounds.height}px",
                maxOf(bounds.width, bounds.height) >= minimum - 1 && minOf(bounds.width, bounds.height) >= shorter - 1)
        }
    }

    private fun SemanticsNode.label(): String = (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onNodeWithContentDescriptionText(label: String) =
        onNode((hasContentDescription(label) or hasText(label)) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))}
