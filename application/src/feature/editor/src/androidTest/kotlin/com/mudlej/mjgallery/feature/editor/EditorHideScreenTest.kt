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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideStyle
import java.util.Locale
import arrow.core.right
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorHideScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel

    private fun show(arabic: Boolean = false, coordinator: DeviceCoordinator = DeviceCoordinator()) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), coordinator, DeviceMutations)
        compose.runOnIdle { model.open(deviceTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) Arabic { EditorRoute(model) {} } else EditorRoute(model) {}
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready && model.preview.value != null }
        compose.waitForIdle()
        val label = if (arabic) "إخفاء" else "Hide"
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()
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

    private fun hides() = checkNotNull(model.state.value.recipe).hides

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun areasAreAddedStyledSteppedOrderedAndDeletedWithoutAGesture() {
        show()
        compose.onNodeWithTag("editor-hide-empty").assertIsDisplayed()
        click("editor-hide-add-rectangle")
        assertEquals(1, hides().size)
        assertEquals(HideStyle.REDACT to EditShape.RECTANGLE, hides().single().style to hides().single().shape)
        compose.onNodeWithTag("editor-hide-area-1").assertIsSelected()
        compose.onNodeWithTag("editor-hide-style-REDACT").assertIsSelected()
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("editor-hide-add-rectangle", "editor-hide-add-ellipse", "editor-hide-delete", "editor-hide-shape", "editor-hide-color-WHITE",
            "editor-hide-edge-minus", "editor-hide-edge-plus").forEach {
            compose.onNodeWithTag(it).performScrollTo()
            compose.waitForIdle()
            val touch = compose.onNodeWithTag(it).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$it $touch", touch.width >= target && touch.height >= target)
        }
        click("editor-hide-color-WHITE")
        assertEquals(HideColor.WHITE.argb, hides().single().color)
        val left = hides().single().frame.left
        click("editor-hide-edge-LEFT")
        click("editor-hide-edge-plus")
        click("editor-hide-edge-plus")
        assertEquals(left + 2, hides().single().frame.left)
        click("editor-hide-shape")
        assertEquals(EditShape.ELLIPSE, hides().single().shape)
        click("editor-hide-style-PIXELATE")
        assertEquals(HideStyle.PIXELATE, hides().single().style)
        compose.onNodeWithTag("editor-hide-strength-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        click("editor-hide-strength-plus")
        assertEquals(41, hides().single().strength)
        compose.onNodeWithTag("editor-hide-ruler-RIGHT").performSemanticsAction(SemanticsActions.SetProgress) { it(390f) }
        compose.waitForIdle()
        assertEquals(390f, hides().single().frame.right)
        click("editor-hide-add-ellipse")
        assertEquals(listOf(EditShape.ELLIPSE, EditShape.ELLIPSE), hides().map { it.shape })
        compose.onNodeWithTag("editor-hide-area-2").assertIsSelected()
        val second = hides().last().id
        click("editor-hide-earlier")
        assertEquals(second, hides().first().id)
        compose.onNodeWithTag("editor-hide-area-1").assertIsSelected()
        click("editor-hide-delete")
        assertEquals(1, hides().size)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(2, hides().size)
        compose.runOnIdle { while (model.state.value.canUndo) model.undo() }
        compose.waitForIdle()
        assertTrue(hides().isEmpty())
    }

    @Test fun theChosenAreaMovesAndResizesByItsHandlesOnThePicture() {
        show()
        click("editor-hide-add-rectangle")
        val start = hides().single().frame
        val moved = drag((start.left + start.right) / 2, (start.top + start.bottom) / 2, 60f, 40f)
        assertTrue("$start -> $moved", moved.left > start.left && moved.top > start.top)
        assertEquals(start.width to start.height, moved.width to moved.height)
        val grown = drag(moved.right, moved.bottom, 30f, 20f)
        assertTrue("$moved -> $grown", grown.right > moved.right && grown.bottom > moved.bottom)
        assertEquals(moved.left to moved.top, grown.left to grown.top)
        repeat(2) { compose.runOnIdle { model.undo() } }
        compose.waitForIdle()
        assertEquals(start, hides().single().frame)
    }

    private fun drag(x: Float, y: Float, dx: Float, dy: Float): com.mudlej.mjgallery.media.edit.ImageRect {
        val overlay = compose.onNodeWithTag("editor-hide-overlay")
        val size = overlay.fetchSemanticsNode().size
        val fit = with(compose.density) { cropStageFit(size.width.toFloat(), size.height.toFloat(), checkNotNull(model.state.value.displaySize)) }
        overlay.performTouchInput {
            down(Offset(fit.originX + x * fit.scale, fit.originY + y * fit.scale))
            repeat(10) { moveBy(Offset(dx / 10, dy / 10)) }
            up()
        }
        compose.waitForIdle()
        return hides().single().frame
    }

    @Test fun thePanelFollowsArabicAndTheEdgesStayLeftToRight() {
        show(arabic = true)
        click("editor-hide-add-rectangle")
        val add = compose.onNodeWithTag("editor-hide-add-rectangle").fetchSemanticsNode().boundsInRoot
        val chip = compose.onNodeWithTag("editor-hide-area-1").fetchSemanticsNode().boundsInRoot
        assertTrue("$add $chip", add.left > chip.left)
        val leftEdge = compose.onNodeWithTag("editor-hide-edge-LEFT").fetchSemanticsNode().boundsInRoot
        val rightEdge = compose.onNodeWithTag("editor-hide-edge-RIGHT").fetchSemanticsNode().boundsInRoot
        assertTrue(leftEdge.left < rightEdge.left)
        compose.onNode(hasText("طمس")).assertIsDisplayed()
    }

    @Test fun theSaveSheetSaysWhereTheUnhiddenOriginalStays() {
        show(coordinator = DeviceCoordinator(EditCommitMode.CONVERT.right()))
        click("editor-hide-add-rectangle")
        click("editor-hide-style-BLUR")
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { model.state.value.replace is ReplaceOffer.Available }
        compose.onNodeWithTag("editor-hide-note").assertIsDisplayed()
        listOf("Save as copy keeps the original, with nothing hidden, where it is now.",
            "Replace original moves the original, with nothing hidden, to Trash.",
            "Pixelate and Blur can sometimes be undone, so do not use them for text. Only Redact is verified in the saved file.").forEach {
            compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("editor-hide-note"))).assertIsDisplayed()
        }
    }
}
