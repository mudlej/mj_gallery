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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.VideoSource
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoEditorScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: VideoEditorViewModel
    private lateinit var engine: DeviceVideoEngine

    private fun show(source: VideoSource = deviceVideoSource(), arabic: Boolean = false, warnings: Set<EditWarning> = emptySet(),
        tile: com.mudlej.mjgallery.domain.media.MediaTile = deviceVideoTile(), output: String = "video/mp4") {
        engine = DeviceVideoEngine(source, warnings, output)
        model = VideoEditorViewModel(SavedStateHandle(), engine, DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(tile) }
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

    private fun tab(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools")))

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun left(tag: String) = bounds(tag).left

    private fun trim() = checkNotNull(model.state.value.trim)

    @Test fun theScreenOffersTrimCropAndAudio() {
        show()
        listOf("Trim", "Crop", "Audio").forEach { tab(it).assertIsDisplayed() }
        compose.onNodeWithTag("fake-video-frame", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("editor-trim-start-slider").assertIsDisplayed()
        compose.onNodeWithTag("editor-play").assertIsDisplayed()
        tab("Crop").performClick()
        compose.onNodeWithTag("editor-horizontal").assertIsDisplayed()
        compose.onNodeWithTag("editor-crop-overlay").assertIsDisplayed()
        compose.onNode(hasContentDescription("Left edge plus 2 pixels")).performScrollTo().assertIsDisplayed()
        tab("Audio").performClick()
        compose.onNodeWithTag("editor-mute").assertIsDisplayed()
        compose.onNodeWithTag("editor-volume-slider").assertIsDisplayed()
    }

    @Test fun theStartSliderSetsTheExactMillisecondAndSeeksThere() {
        show()
        assertEquals("0:00.000", state("editor-trim-start"))
        assertEquals("0:10.000", state("editor-trim-end"))
        assertEquals("Length 0:10.000", text("editor-trim-length"))
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_250f) }
        compose.waitForIdle()
        assertEquals("0:01.250", state("editor-trim-start"))
        assertEquals("Length 0:08.750", text("editor-trim-length"))
        assertEquals(1_250L, engine.session.seeks.last())
        assertEquals("0:01.250 / 0:10.000", text("editor-trim-position"))
        compose.runOnIdle { assertTrue(model.state.value.canUndo) }
    }

    @Test fun plusOneFrameMovesTheStartByExactlyOneFrame() {
        show()
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(2_000f) }
        compose.onNode(hasContentDescription("Move start forward one frame")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(2_033L, trim().trimStartMs)
        assertEquals("0:02.033", state("editor-trim-start"))
        compose.onNode(hasContentDescription("Move start back one frame")).performClick()
        compose.onNode(hasContentDescription("Move start back one frame")).performClick()
        compose.waitForIdle()
        assertEquals(1_966L, trim().trimStartMs)
        compose.onNodeWithTag("editor-trim-end").performClick()
        compose.onNode(hasContentDescription("Move end back one frame")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(9_966L, trim().trimEndMs)
        assertEquals(9_933L, engine.session.seeks.last())
    }

    @Test fun theEndCannotPassTheStart() {
        show()
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(5_000f) }
        compose.onNodeWithTag("editor-trim-end-slider").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.waitForIdle()
        assertEquals(5_100L, trim().trimEndMs)
        assertEquals("0:05.100", state("editor-trim-end"))
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(9_000f) }
        compose.waitForIdle()
        assertEquals(5_000L, trim().trimStartMs)
    }

    @Test fun inArabicTheTrimControlsStayLeftToRight() {
        show(arabic = true)
        tab("قصّ المدة").assertIsDisplayed()
        assertTrue("start before end", left("editor-trim-start") < left("editor-trim-end"))
        assertTrue("back before forward", left("editor-trim-back") < left("editor-trim-forward"))
        assertTrue("position after forward", left("editor-trim-forward") < left("editor-trim-playhead"))
        compose.onNodeWithTag("editor-trim-ruler").performTouchInput { click(centerLeft.copy(x = width * 0.25f)) }
        compose.waitForIdle()
        val start = trim().trimStartMs
        assertTrue("start $start follows the touch from the left", start in 1_200L..2_800L)
        compose.onNodeWithTag("editor-timeline").performScrollTo()
        assertTrue("start handle left of end handle", left("editor-timeline-start") < left("editor-timeline-end"))
        val handle = compose.onNodeWithTag("editor-timeline-start").fetchSemanticsNode()
        val thumb = compose.onNodeWithTag("editor-trim-start-slider").fetchSemanticsNode()
        assertTrue("the ruler thumb sits under the strip's start", thumb.positionInRoot.y >= handle.positionInRoot.y + handle.size.height - 1)
        tab("اقتصاص").performClick()
        compose.onNodeWithTag("editor-horizontal").performTouchInput { click(centerLeft.copy(x = width * 0.3f)) }
        compose.waitForIdle()
        val cropLeft = model.state.value.displayCrop!!.left
        assertTrue("crop left $cropLeft", cropLeft in 300..700 && cropLeft % 2 == 0)
    }

    @Test fun theStepButtonsFollowTheChosenEndAndTheScissorsCutAtThePosition() {
        show()
        compose.onNodeWithTag("editor-trim-start").assertIsSelected()
        compose.onNodeWithTag("editor-trim-end-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(8_000f) }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-trim-end").assertIsSelected()
        compose.onNode(hasContentDescription("Move end forward one frame")).performClick()
        compose.waitForIdle()
        assertEquals(8_033L, trim().trimEndMs)
        compose.onNodeWithTag("editor-trim-start").performClick()
        compose.runOnIdle { model.scrub(3_000) }
        compose.onNode(hasContentDescription("Set start to the current position")).performClick()
        compose.waitForIdle()
        assertEquals(3_000L, trim().trimStartMs)
    }

    @Test fun theTimelineHandlesAreLabelledWith48DpTargets() {
        show()
        compose.onNodeWithTag("editor-timeline").performScrollTo()
        val minimum = with(compose.density) { 48.dp.toPx() }
        listOf("Start handle", "End handle").forEach { label ->
            val node = compose.onNode(hasContentDescription(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                .fetchSemanticsNode()
            val bounds = node.touchBoundsInRoot
            assertTrue("$label is ${bounds.width}×${bounds.height}", bounds.width >= minimum - 1 && bounds.height >= minimum - 1)
        }
        compose.onNode(hasContentDescription("End handle")).performSemanticsAction(SemanticsActions.SetProgress) { it(7_500f) }
        compose.waitForIdle()
        assertEquals(7_500L, trim().trimEndMs)
        val state = compose.onNode(hasContentDescription("Start handle")).fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]
        assertEquals("0:00.000", withoutBidiControls(state))
        compose.runOnIdle { assertTrue(model.thumbnails.value.orEmpty().isNotEmpty()) }
    }

    @Test fun muteDisablesTheVolumeSliderAndASilentVideoSaysSo() {
        show()
        tab("Audio").performClick()
        compose.onNodeWithTag("editor-volume-slider").assertIsEnabled()
        compose.onNodeWithTag("editor-volume-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        assertEquals("40%", text("editor-volume-value"))
        compose.onNodeWithTag("editor-mute").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-volume-slider").assertIsNotEnabled()
        compose.runOnIdle { assertTrue(trim().muted) }
    }

    private fun volumeTo(value: Float) {
        compose.onNodeWithTag("editor-volume-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.waitForIdle()
    }

    private fun checkBoost(audioTab: String, limited: String, spoken: String, locale: Locale) {
        tab(audioTab).performClick()
        compose.waitForIdle()
        val slider = compose.onNodeWithTag("editor-volume-slider").fetchSemanticsNode()
        val range = slider.config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..200f, range.range)
        assertEquals(100f, range.current)
        val panel = bounds("editor-panel")
        val width = bounds("editor-volume-slider").width
        compose.onAllNodes(hasTestTag("editor-volume-hint")).assertCountEquals(0)
        volumeTo(150f)
        compose.runOnIdle { assertEquals(150, trim().volume) }
        val percent = java.text.NumberFormat.getPercentInstance(locale)
        assertEquals(withoutBidiControls(percent.format(1.5)), text("editor-volume-value"))
        compose.onNodeWithTag("editor-volume-hint", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(limited, text("editor-volume-hint"))
        assertEquals("${withoutBidiControls(percent.format(1.5))}. $spoken", state("editor-volume-slider"))
        assertEquals("the panel keeps its height", panel.height, bounds("editor-panel").height, 0.5f)
        assertEquals("the slider keeps its width", width, bounds("editor-volume-slider").width, 0.5f)
        assertTrue("the hint stays inside the volume row", bounds("editor-volume-hint").bottom <= bounds("editor-volume-slider").bottom + 2)
        volumeTo(250f)
        compose.runOnIdle { assertEquals(200, trim().volume) }
        volumeTo(80f)
        compose.runOnIdle { assertEquals(80, trim().volume) }
        compose.onAllNodes(hasTestTag("editor-volume-hint")).assertCountEquals(0)
        assertEquals(withoutBidiControls(percent.format(0.8)), state("editor-volume-slider"))
    }

    @Test fun theVolumeGoesToTwiceFullAndSaysWhenLoudPartsAreLimited() {
        show()
        checkBoost("Audio", "Loud parts limited", "Loud parts are limited to avoid distortion.", Locale.ENGLISH)
        volumeTo(180f)
        compose.onNodeWithTag("editor-mute").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("editor-volume-hint")).assertCountEquals(0)
    }

    @Test fun theArabicVolumeHintAndReadoutSitBesideTheMirroredSlider() {
        show(arabic = true)
        checkBoost("الصوت", "الأجزاء العالية محدودة", "تُخفَّض الأجزاء العالية لتجنّب التشويه.", Locale.forLanguageTag("ar"))
        volumeTo(200f)
        val slider = bounds("editor-volume-slider")
        assertTrue("readout left of the slider", bounds("editor-volume-value").right <= slider.left + 1)
        val hint = bounds("editor-volume-hint")
        assertEquals("hint aligned with the readout", bounds("editor-volume-value").left, hint.left, 1f)
        assertTrue("hint $hint on the readout's side of the slider $slider", hint.center.x < slider.center.x)
    }

    @Test fun aVideoWithoutSoundShowsOneSentence() {
        show(deviceVideoSource(hasAudio = false))
        tab("Audio").performClick()
        compose.onNodeWithText("This video has no sound.").assertIsDisplayed()
        compose.onAllNodes(hasTestTag("editor-mute")).assertCountEquals(0)
    }

    @Test fun saveOpensTheSheetWithThreeActionsAndNoneSelected() {
        show()
        compose.onNodeWithTag("editor-save").assertIsNotEnabled()
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.onNodeWithTag("editor-save").assertIsEnabled().performClick()
        compose.waitForIdle()
        listOf("Save as copy", "Replace original", "Cancel").forEach {
            compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertIsDisplayed()
        }
        compose.onAllNodes(hasTestTag("editor-save-copy-detail")).assertCountEquals(0)
        compose.onAllNodesWithText("Overwrites the original", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("editor-replace").assertIsEnabled()
        compose.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On) and
            hasAnyAncestor(hasTestTag("editor-commit-sheet"))).assertCountEquals(0)
        compose.onNodeWithTag("editor-remove-metadata")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithTag("editor-commit-cancel").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("editor-commit-sheet")).assertCountEquals(0)
    }

    @Test fun aVideoInAnotherFormatOffersReplaceAsAConversionAndNamesItsLosses() {
        show(deviceVideoSource(mime = "video/quicktime"), warnings = setOf(EditWarning.FORMAT_CONVERSION, EditWarning.HDR_NOT_KEPT),
            tile = deviceVideoTile().copy(mimeType = "video/quicktime", displayName = "VID_8.mov"))
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-replace").assertIsEnabled()
        val detail = withoutBidiControls(compose.onNodeWithTag("editor-replace-detail", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString(""))
        assertTrue(detail, detail == "Saves the edited video as MP4 next to the original, then moves the original to Trash." ||
            detail.startsWith("Replace original first needs access to saved locations"))
        assertEquals("This video is saved as MP4 because its format cannot be kept.", warning(EditWarning.FORMAT_CONVERSION))
        compose.onNodeWithText("This HDR video is converted to standard range, so its extra brightness is not kept.").assertIsDisplayed()
        compose.onNodeWithTag("editor-save-copy").assertIsEnabled()
    }

    private fun warning(warning: EditWarning) = withoutBidiControls(compose.onNodeWithTag("editor-warning-${warning.name}",
        useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

    @Test fun aWebmSaveNamesTheCodecsItReencodesInEnglishAndArabic() {
        val all = setOf(EditWarning.VIDEO_REENCODED, EditWarning.AUDIO_REENCODED, EditWarning.DATE_NOT_KEPT, EditWarning.LOCATION_NOT_KEPT)
        show(deviceVideoSource(mime = "video/webm"), warnings = all, tile = deviceVideoTile().copy(mimeType = "video/webm"), output = "video/webm")
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        assertEquals("The picture is saved as VP9, so it is re-encoded and may lose a little quality.", warning(EditWarning.VIDEO_REENCODED))
        assertEquals("The sound is saved as Opus, so it is re-encoded.", warning(EditWarning.AUDIO_REENCODED))
        assertEquals("A WebM file cannot hold the recording time, so it is not kept.", warning(EditWarning.DATE_NOT_KEPT))
        assertEquals("A WebM file cannot hold a location, so it is not kept.", warning(EditWarning.LOCATION_NOT_KEPT))
    }

    @Test fun aWebmSaveNamesTheCodecsInArabic() {
        show(deviceVideoSource(mime = "video/webm"), arabic = true, warnings = setOf(EditWarning.VIDEO_REENCODED),
            tile = deviceVideoTile().copy(mimeType = "video/webm"), output = "video/webm")
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        assertEquals("تُحفظ الصورة بترميز VP9، لذا يُعاد ترميزها وقد تفقد قليلًا من جودتها.", warning(EditWarning.VIDEO_REENCODED))
    }

    @Test fun aSaveCancelledFromTheNotificationStaysOnScreenAsAMessage() {
        show()
        engine.cancelledOutside = true
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("editor-save-copy").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Saving was cancelled. Nothing was changed.").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithText("Saving was cancelled. Nothing was changed.").assertIsDisplayed()
        compose.runOnIdle { assertEquals(EditorCommitStage.None, model.state.value.commit) }
        compose.mainClock.autoAdvance = true
    }
}
