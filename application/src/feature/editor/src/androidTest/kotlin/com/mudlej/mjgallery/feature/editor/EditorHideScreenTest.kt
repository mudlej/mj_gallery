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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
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

    private fun more(label: String) {
        compose.onNodeWithTag("editor-hide-more").performClick()
        compose.onNodeWithText(label).performClick()
        compose.waitForIdle()
    }

    @Test fun areasAreAddedStyledSteppedOrderedAndDeletedWithoutAGesture() {
        show()
        compose.onNodeWithTag("editor-hide-empty").assertIsDisplayed()
        click("editor-hide-add")
        assertEquals(1, hides().size)
        assertEquals(HideStyle.REDACT to EditShape.RECTANGLE, hides().single().style to hides().single().shape)
        compose.onNodeWithTag("editor-hide-style-REDACT").assertIsSelected()
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        fun assertTargets(tags: List<String>) = tags.forEach {
            compose.onNodeWithTag(it).performScrollTo()
            compose.waitForIdle()
            val touch = compose.onNodeWithTag(it).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$it $touch", touch.width >= target && touch.height >= target)
        }
        assertTargets(listOf("editor-hide-add", "editor-hide-delete", "editor-hide-shape", "editor-hide-color-WHITE", "editor-hide-more"))
        click("editor-hide-color-WHITE")
        assertEquals(HideColor.WHITE.argb, hides().single().color)
        compose.onAllNodesWithTag("editor-hide-edge-LEFT").assertCountEquals(0)
        compose.onAllNodesWithTag("editor-hide-horizontal").assertCountEquals(0)
        more("Move and resize")
        assertTargets(listOf("editor-hide-edge-minus", "editor-hide-edge-plus"))
        val left = hides().single().frame.left
        click("editor-hide-edge-LEFT")
        click("editor-hide-edge-plus")
        click("editor-hide-edge-plus")
        assertEquals(left + 2, hides().single().frame.left)
        compose.onNodeWithTag("editor-hide-ruler-RIGHT").performSemanticsAction(SemanticsActions.SetProgress) { it(390f) }
        compose.waitForIdle()
        assertEquals(390f, hides().single().frame.right)
        click("editor-hide-place-done")
        compose.onAllNodesWithTag("editor-hide-edge-LEFT").assertCountEquals(0)
        click("editor-hide-shape")
        assertEquals(EditShape.ELLIPSE, hides().single().shape)
        click("editor-hide-style-PIXELATE")
        assertEquals(HideStyle.PIXELATE, hides().single().style)
        compose.onNodeWithTag("editor-hide-strength-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        assertEquals(40, hides().single().strength)
        click("editor-hide-add")
        assertEquals(listOf(EditShape.ELLIPSE, EditShape.ELLIPSE), hides().map { it.shape })
        assertEquals(listOf(HideStyle.PIXELATE, HideStyle.PIXELATE), hides().map { it.style })
        assertEquals(40, hides().last().strength)
        val second = hides().last().id
        more("Send backward")
        assertEquals(second, hides().first().id)
        click("editor-hide-delete")
        assertEquals(1, hides().size)
        compose.onAllNodesWithTag("editor-hide-delete").assertCountEquals(0)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(2, hides().size)
        compose.runOnIdle { while (model.state.value.canUndo) model.undo() }
        compose.waitForIdle()
        assertTrue(hides().isEmpty())
    }

    @Test fun aDragOverThePictureHidesWhatItCoversInTheChosenStyle() {
        show()
        click("editor-hide-style-BLUR")
        assertTrue(hides().isEmpty())
        val drawn = drag(60f, 50f, 120f, 90f)
        assertEquals(HideStyle.BLUR, hides().single().style)
        assertTrue("$drawn", kotlin.math.abs(drawn.left - 60f) <= 2f && kotlin.math.abs(drawn.top - 50f) <= 2f)
        assertTrue("$drawn", drawn.width > 40f && drawn.height > 30f)
        compose.onNodeWithTag("editor-hide-delete").assertIsDisplayed()
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertTrue("one drag is one step", hides().isEmpty())
        compose.runOnIdle { model.redo() }
        compose.waitForIdle()
        val overlay = compose.onNodeWithTag("editor-hide-overlay")
        val size = overlay.fetchSemanticsNode().size
        val fit = with(compose.density) { cropStageFit(size.width.toFloat(), size.height.toFloat(), checkNotNull(model.state.value.displaySize)) }
        overlay.performTouchInput { click(Offset(fit.originX + 300f * fit.scale, fit.originY + 250f * fit.scale)) }
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-hide-delete").assertCountEquals(0)
        assertEquals(1, hides().size)
    }

    @Test fun theChosenAreaMovesAndResizesByItsHandlesOnThePicture() {
        show()
        click("editor-hide-add")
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
        return hides().last().frame
    }

    @Test fun thePanelFollowsArabicAndTheEdgesStayLeftToRight() {
        show(arabic = true)
        click("editor-hide-add")
        val add = compose.onNodeWithTag("editor-hide-add").fetchSemanticsNode().boundsInRoot
        val style = compose.onNodeWithTag("editor-hide-style-REDACT").fetchSemanticsNode().boundsInRoot
        assertTrue("$add $style", add.left < style.left)
        compose.onNode(hasContentDescription("طمس") and hasTestTag("editor-hide-style-REDACT")).assertIsDisplayed()
        more("تحريك وتغيير الحجم")
        val leftEdge = compose.onNodeWithTag("editor-hide-edge-LEFT").fetchSemanticsNode().boundsInRoot
        val rightEdge = compose.onNodeWithTag("editor-hide-edge-RIGHT").fetchSemanticsNode().boundsInRoot
        assertTrue(leftEdge.left < rightEdge.left)
    }

    @Test fun theSaveSheetSaysWhereTheUnhiddenOriginalStays() {
        show(coordinator = DeviceCoordinator(EditCommitMode.CONVERT.right()))
        click("editor-hide-add")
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
