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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.media.edit.MarkTextBody
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.StrokePoints
import com.mudlej.mjgallery.media.edit.TextMark
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorMarkupScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "markup-screen-test").apply {
        deleteRecursively()
    }
    private lateinit var model: EditorViewModel

    @After fun clean() {
        root.deleteRecursively()
    }

    private fun show(arabic: Boolean = false) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations, FileEditSessionStore(root))
        compose.runOnIdle {
            model.open(deviceTile())
            model.selectTool(EditorTool("markup"))
        }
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

    private val marks get() = checkNotNull(model.state.value.recipe).marks

    private fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.left

    private fun assertTarget(tag: String) {
        val touch = compose.onNodeWithTag(tag).fetchSemanticsNode().touchBoundsInRoot
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        assertTrue("$tag $touch", touch.width >= target && touch.height >= target)
    }

    @Test fun shapesAreAddedMovedResizedOrderedAndDeletedWithoutAGesture() {
        show()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performScrollTo().performClick()
        listOf("editor-mark-mode-RECTANGLE", "editor-mark-colour-BLUE", "editor-mark-add").forEach(::assertTarget)
        compose.onNodeWithTag("editor-mark-colour-BLUE").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-add").performClick()
        compose.waitForIdle()
        val added = marks.single() as ShapeMark
        assertEquals(MarkColour.BLUE.argb, added.color)
        listOf("editor-mark-right", "editor-mark-larger", "editor-mark-delete").forEach(::assertTarget)
        compose.onNodeWithTag("editor-mark-right").performClick()
        compose.waitForIdle()
        val moved = marks.single() as ShapeMark
        assertEquals(added.frame.width, moved.frame.width, 1e-3f)
        assertEquals(1.5f, moved.frame.left - added.frame.left, 1e-3f)
        compose.onNodeWithTag("editor-mark-larger").performClick()
        compose.waitForIdle()
        assertEquals(moved.frame.width * 1.05f, (marks.single() as ShapeMark).frame.width, 0.01f)
        compose.onNodeWithTag("editor-mark-across-RIGHT").performSemanticsAction(SemanticsActions.SetProgress) { it(380f) }
        compose.waitForIdle()
        assertEquals(380f, (marks.single() as ShapeMark).frame.right, 0.01f)
        compose.onNodeWithTag("editor-mark-done").performClick()
        compose.onNodeWithTag("editor-mark-mode-ELLIPSE").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-add").performClick()
        compose.waitForIdle()
        assertEquals(2, marks.size)
        compose.onNodeWithTag("editor-mark-backward").performClick()
        compose.waitForIdle()
        assertEquals(listOf(2L, 1L), marks.map { it.id })
        compose.onNodeWithTag("editor-mark-delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf(1L), marks.map { it.id })
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(listOf(2L, 1L), marks.map { it.id })
    }

    @Test fun aPenDragBecomesAStrokeWhosePointsAreKept() {
        show()
        compose.onNodeWithTag("editor-mark-mode-PEN").performScrollTo().performClick()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            val from = center - Offset(width * 0.2f, 0f)
            down(from)
            repeat(20) { moveTo(from + Offset(width * 0.02f * it, height * 0.01f * (it % 5))) }
            up()
        }
        compose.waitUntil(5_000) { marks.isNotEmpty() }
        val stroke = marks.single() as StrokeMark
        assertTrue(stroke.bounds.width > 40f)
        val points = runBlocking { model.contents.read(stroke.points) }
        assertNotNull(points?.let(StrokePoints::decode))
    }

    @Test fun inArabicATypedTextIsRightToLeftAndTheImageRowsStayLeftToRight() {
        show(arabic = true)
        compose.onNodeWithTag("editor-mark-mode-TEXT").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-add").performClick()
        compose.onNodeWithTag("editor-text-field").performTextInput("مرحبا ١٢٣")
        compose.onNodeWithTag("editor-text-font-SERIF").performScrollTo().performClick()
        compose.onNodeWithTag("editor-text-look-PLATE").performClick()
        compose.onNodeWithTag("editor-text-ok").performClick()
        compose.waitUntil(5_000) { marks.isNotEmpty() }
        val text = marks.single() as TextMark
        assertEquals(MarkFont.SERIF.key, text.font)
        val body = checkNotNull(runBlocking { model.contents.read(text.body) }?.let(MarkTextBody::decode))
        assertTrue(body.rightToLeft)
        assertEquals("ar", body.locale)
        compose.waitForIdle()
        assertTrue("left before right", left("editor-mark-left") < left("editor-mark-right"))
        assertTrue("modes mirror", left("editor-mark-done") > left("editor-mark-delete"))
    }
}
