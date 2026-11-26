package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.VideoSpeed
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoEditorSpeedScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: VideoEditorViewModel
    private val arabicLocale = Locale.forLanguageTag("ar")

    private fun show(arabic: Boolean = false, warnings: Set<EditWarning> = emptySet(), frameRate: Int? = null) {
        model = VideoEditorViewModel(SavedStateHandle(), DeviceVideoEngine(deviceVideoSource(), warnings, frameRate = frameRate),
            DeviceCoordinator(), DeviceMutations)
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
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(arabicLocale) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration,
            LocalResources provides context.resources, LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalActivityResultRegistryOwner provides compose.activity,
            LocalOnBackPressedDispatcherOwner provides compose.activity, content = content)
    }

    private fun text(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    private fun tab(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools")))

    private fun chip(speed: Int) = compose.onNodeWithTag("editor-speed-$speed")

    private fun choose(speed: Int) {
        chip(speed).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun number(value: Double, locale: Locale, digits: Int = 2) =
        NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = digits }.format(value)

    private fun speed() = checkNotNull(model.state.value.trim).speed

    @Test fun theSpeedTabOffersNineSpeedsAsLabelledChoicesWith48DpTargets() {
        show()
        tab("Speed").performScrollTo().performClick()
        compose.waitForIdle()
        val minimum = with(compose.density) { 48.dp.toPx() }
        for (step in VideoSpeed.STEPS) {
            val node = chip(step).performScrollTo().fetchSemanticsNode()
            assertEquals("${number(step / 100.0, Locale.ENGLISH)}×", withoutBidiControls(node.config[SemanticsProperties.Text].joinToString("")))
            assertEquals(Role.RadioButton, node.config[SemanticsProperties.Role])
            assertEquals("${number(step / 100.0, Locale.ENGLISH)} times normal speed",
                node.config[SemanticsProperties.ContentDescription].single())
            assertTrue("$step target ${node.touchBoundsInRoot}", node.touchBoundsInRoot.height >= minimum - 1 &&
                node.touchBoundsInRoot.width >= minimum - 1)
        }
        chip(100).assertIsSelected()
        assertEquals("Saved length 0:10.000", text("editor-speed-length"))
        choose(200)
        assertEquals(VideoSpeed(200), speed())
        chip(200).assertIsSelected()
        assertEquals("Saved length 0:05.000", text("editor-speed-length"))
        assertEquals("The sound keeps its pitch.", text("editor-speed-note"))
        choose(50)
        assertEquals("Saved length 0:20.000", text("editor-speed-length"))
        assertEquals("Slowed down, the video shows 15 frames a second instead of 30, so motion looks less smooth.", text("editor-speed-note"))
        choose(75)
        assertEquals("Slowed down, the video shows 22.5 frames a second instead of 30, so motion looks less smooth.", text("editor-speed-note"))
        tab("Trim").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-trim-start-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(1_000f) }
        compose.waitForIdle()
        assertEquals("the trim length is the result's", "Length 0:12.000", text("editor-trim-length"))
        assertEquals(1_000L, checkNotNull(model.state.value.trim).trimStartMs)
    }

    @Test fun aSpeedThatWouldLeaveAPartTooShortIsNotOffered() {
        show()
        compose.runOnIdle {
            model.setEnd(300)
            model.commitTrim()
        }
        tab("Speed").performScrollTo().performClick()
        compose.waitForIdle()
        chip(400).performScrollTo().assertIsNotEnabled()
        choose(300)
        assertEquals(VideoSpeed(300), speed())
    }

    @Test fun inArabicTheSpeedsUseTheReadersDigitsAndRunRightToLeft() {
        show(arabic = true)
        tab("السرعة").performScrollTo().performClick()
        compose.waitForIdle()
        val first = chip(25).performScrollTo().fetchSemanticsNode()
        assertEquals("${number(0.25, arabicLocale)}×", withoutBidiControls(first.config[SemanticsProperties.Text].joinToString("")))
        assertEquals("السرعة العادية مضروبة في ${number(0.25, arabicLocale)}", first.config[SemanticsProperties.ContentDescription].single())
        val second = chip(50).fetchSemanticsNode()
        assertTrue("0.25 sits right of 0.5 in RTL", first.boundsInRoot.left > second.boundsInRoot.left)
        choose(50)
        val times = TrimTimeFormat(arabicLocale)
        assertEquals("المدة بعد الحفظ ${times.format(20_000)}", text("editor-speed-length"))
        assertEquals("مع الإبطاء يعرض الفيديو ${number(15.0, arabicLocale, 1)} إطار/ثانية بدل ${number(30.0, arabicLocale, 1)}، " +
            "فتبدو الحركة أقل سلاسة.", text("editor-speed-note"))
        choose(150)
        assertEquals("يحتفظ الصوت بطبقته.", text("editor-speed-note"))
    }

    private fun sheet(arabic: Boolean): Pair<String, String> {
        show(arabic = arabic, warnings = setOf(EditWarning.SPEED_REENCODED, EditWarning.FRAMES_DROPPED), frameRate = 60)
        compose.runOnIdle { model.setSpeed(VideoSpeed(400)) }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        return text("editor-warning-SPEED_REENCODED") to text("editor-warning-FRAMES_DROPPED")
    }

    @Test fun theSaveSheetNamesTheSpeedAndTheDroppedFrames() {
        val (speedText, framesText) = sheet(arabic = false)
        assertEquals("A new speed re-encodes the picture and the sound, so they may lose a little quality.", speedText)
        assertEquals("This phone cannot save that many frames a second, so some are dropped and the video plays at 60 frames a second.",
            framesText)
    }

    @Test fun theSaveSheetNamesTheSpeedAndTheDroppedFramesInArabic() {
        val (speedText, framesText) = sheet(arabic = true)
        assertEquals("تغيير السرعة يعيد ترميز الصورة والصوت، لذا قد تفقد بعض الجودة.", speedText)
        assertEquals("لا يستطيع هذا الهاتف حفظ هذا العدد من الإطارات في الثانية، لذا تُحذف بعضها ويُعرض الفيديو بمعدل " +
            "${NumberFormat.getIntegerInstance(arabicLocale).format(60)} إطار/ثانية.", framesText)
    }

    @Test fun theChosenSpeedIsMarkedSelectedForAccessibility() {
        show()
        tab("Speed").performScrollTo().performClick()
        compose.waitForIdle()
        choose(125)
        chip(125).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        chip(100).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }
}
