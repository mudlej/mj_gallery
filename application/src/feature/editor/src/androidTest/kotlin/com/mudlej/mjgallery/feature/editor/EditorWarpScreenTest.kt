package com.mudlej.mjgallery.feature.editor

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.PictureWarp
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorWarpScreenTest {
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

    private fun warp() = checkNotNull(model.state.value.recipe).warp

    private fun inside(): Boolean = checkNotNull(model.state.value.recipe).let { PictureWarp.of(it.warp, 400, 300)?.contains(it.crop) ?: true }

    private fun text(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    private fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.left

    private fun degrees(locale: Locale, tenths: Int): String {
        val format = NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 1; maximumFractionDigits = 1 }
        return (if (tenths > 0) "+" else if (tenths < 0) "−" else "") + format.format(kotlin.math.abs(tenths) / 10.0) + "°"
    }

    private fun mode(name: String) {
        compose.onNodeWithTag("editor-crop-mode-$name").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun everyWarpValueIsReachableWithStepsAndTheFrameStaysInside() {
        show()
        compose.onNodeWithTag("editor-horizontal").assertIsDisplayed()
        compose.onAllNodesWithTag("editor-warp-value").assertCountEquals(0)
        compose.onAllNodesWithTag("editor-crop-modes").assertCountEquals(0)
        compose.onNodeWithContentDescription("Rotate right").assertIsDisplayed()
        compose.onNodeWithContentDescription("Flip vertical").assertIsDisplayed()
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-edge-LEFT").assertCountEquals(0)
        compose.onNodeWithTag("editor-crop-mode-STRAIGHTEN").assertIsSelected()
        assertEquals(degrees(Locale.ENGLISH, 0), text("editor-warp-value"))
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("editor-warp-minus", "editor-warp-plus", "editor-crop-more").forEach {
            val touch = compose.onNodeWithTag(it).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$it $touch", touch.width >= target && touch.height >= target)
        }
        compose.onNode(hasTestTag("editor-warp-plus") and hasContentDescription("Straighten up one step")).performClick()
        compose.waitForIdle()
        assertEquals(EditWarp(1, 0, 0), warp())
        assertEquals("+0.1°", text("editor-warp-value"))
        compose.onNodeWithTag("editor-warp-STRAIGHTEN-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(123f) }
        compose.waitForIdle()
        assertEquals(123, warp().straighten)
        assertEquals("+12.3°", text("editor-warp-value"))
        assertTrue(inside())
        compose.onNodeWithTag("editor-warp-minus").performClick()
        compose.waitForIdle()
        assertEquals(122, warp().straighten)
        mode("VERTICAL")
        compose.waitForIdle()
        compose.onNodeWithTag("editor-warp-VERTICAL-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        compose.waitForIdle()
        assertEquals(EditWarp(122, 100, 0), warp())
        assertTrue(inside())
        mode("HORIZONTAL")
        compose.waitForIdle()
        repeat(3) { compose.onNodeWithTag("editor-warp-minus").performClick() }
        compose.waitForIdle()
        assertEquals(EditWarp(122, 100, -3), warp())
        assertEquals("−3", text("editor-warp-value"))
        compose.onNodeWithTag("editor-warp-reset").performClick()
        compose.waitForIdle()
        assertEquals(0, warp().horizontal)
        assertTrue(inside())
        mode("FRAME")
        compose.waitForIdle()
        val plus = compose.onNodeWithTag("editor-edge-plus").fetchSemanticsNode()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("edge plus ${plus.boundsInRoot} in $root", root.contains(plus.boundsInRoot.center))
        compose.onNodeWithTag("editor-edge-plus").performClick()
        compose.waitForIdle()
        assertTrue(inside())
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-edge-plus").assertCountEquals(0)
        compose.onNodeWithTag("editor-horizontal").assertIsDisplayed()
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertTrue(inside())
    }

    @Test fun inArabicTheWarpRowRunsLeftToRightWithTheReadersDigits() {
        show(arabic = true)
        compose.onNodeWithTag("editor-crop-more").performClick()
        compose.waitForIdle()
        assertTrue("minus before plus", left("editor-warp-minus") < left("editor-warp-plus"))
        assertTrue("value before slider", left("editor-warp-value") < left("editor-warp-STRAIGHTEN-slider"))
        compose.onNode(hasTestTag("editor-warp-STRAIGHTEN-slider") and hasContentDescription("التقويم"))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(-77f) }
        compose.waitForIdle()
        assertEquals(-77, warp().straighten)
        assertEquals(degrees(Locale.forLanguageTag("ar"), -77), text("editor-warp-value"))
        compose.onNodeWithTag("editor-warp-plus").performClick()
        compose.waitForIdle()
        assertEquals(-76, warp().straighten)
        assertTrue(inside())
    }
}
