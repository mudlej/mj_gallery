package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.emoji2.emojipicker.EmojiPickerView
import androidx.lifecycle.SavedStateHandle
import androidx.test.espresso.Espresso
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.MarkTextBody
import com.mudlej.mjgallery.media.edit.PictureFailure
import com.mudlej.mjgallery.media.edit.PictureImport
import com.mudlej.mjgallery.media.edit.PictureMark
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.StoredPicture
import com.mudlej.mjgallery.media.edit.StrokePoints
import com.mudlej.mjgallery.media.edit.TextLook
import com.mudlej.mjgallery.media.edit.TextMark
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import arrow.core.left
import arrow.core.right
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

    private fun show(arabic: Boolean = false, picker: PicturePicker? = null, pictures: PictureImport? = null) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations, FileEditSessionStore(root),
            pictures)
        compose.runOnIdle {
            model.open(deviceTile())
            model.selectTool(EditorTool("markup"))
        }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                CompositionLocalProvider(LocalPicturePicker provides picker) {
                    if (arabic) Arabic { EditorRoute(model) {} } else EditorRoute(model) {}
                }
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

    private fun more(label: Int, arabic: Boolean = false) {
        val context = if (!arabic) compose.activity else
            compose.activity.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag("ar")) })
        compose.onNodeWithTag("editor-mark-more").performClick()
        compose.onNodeWithText(context.getString(label)).performClick()
        compose.waitForIdle()
    }

    private fun screenPoint(x: Float, y: Float): Offset {
        val node = compose.onNodeWithTag("editor-markup-overlay").fetchSemanticsNode()
        val inset = with(compose.density) { PREVIEW_INSET.toPx() }
        val fit = previewFit(Size(node.size.width.toFloat(), node.size.height.toFloat()), PixelSize(400, 300), EditCrop(0, 0, 400, 300),
            inset)
        return Offset(fit.originX + x * fit.scale, fit.originY + y * fit.scale)
    }

    @Test fun shapesAreAddedMovedResizedOrderedAndDeletedWithoutAGesture() {
        show()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        MarkupMode.entries.map { "editor-mark-mode-${it.name}" }.forEach(::assertTarget)
        listOf("editor-mark-colour-BLUE", "editor-mark-width-THICK").forEach(::assertTarget)
        compose.onNodeWithTag("editor-mark-colour-BLUE").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.waitForIdle()
        val added = marks.single() as ShapeMark
        assertEquals(MarkColour.BLUE.argb, added.color)
        listOf("editor-mark-delete", "editor-mark-more").forEach(::assertTarget)
        compose.onNodeWithTag("editor-mark-width-THICK").performClick()
        compose.waitForIdle()
        assertEquals(MarkWidth.THICK.fraction, (marks.single() as ShapeMark).width, 1e-6f)
        more(R.string.editor_mark_place)
        listOf("editor-mark-right", "editor-mark-larger", "editor-mark-done").forEach(::assertTarget)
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
        compose.onNodeWithTag("editor-mark-mode-ELLIPSE").performClick()
        compose.onNodeWithTag("editor-mark-mode-ELLIPSE").performClick()
        compose.waitForIdle()
        assertEquals(2, marks.size)
        more(R.string.editor_mark_backward)
        assertEquals(listOf(2L, 1L), marks.map { it.id })
        compose.onNodeWithTag("editor-mark-delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf(1L), marks.map { it.id })
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(listOf(2L, 1L), marks.map { it.id })
    }

    @Test fun aTapSelectsAShapeAndATapElsewhereEndsTheSelection() {
        show()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-mark-mode-PEN").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-mark-delete").assertDoesNotExist()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(screenPoint(200f, 105f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-mark-delete").assertExists()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(center - Offset(width * 0.4f, 0f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-mark-delete").assertDoesNotExist()
        assertEquals(1, marks.size)
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(center - Offset(width * 0.4f, 0f)) }
        compose.waitUntil(5_000) { marks.size == 2 }
        assertTrue(marks.last() is StrokeMark)
    }

    @Test fun aPenDragBecomesAStrokeWhosePointsAreKept() {
        show()
        compose.onNodeWithTag("editor-mark-mode-PEN").performClick()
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
        compose.onNodeWithTag("editor-mark-mode-TEXT").performClick()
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
        assertTrue("actions mirror", left("editor-mark-edit-text") > left("editor-mark-delete"))
        more(R.string.editor_mark_place, arabic = true)
        assertTrue("left before right", left("editor-mark-left") < left("editor-mark-right"))
    }

    @Test fun aSecondShapeDrawnInsideTheFirstIsANewMark() {
        show()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            val from = center - Offset(width * 0.3f, height * 0.2f)
            down(from)
            moveTo(center + Offset(width * 0.3f, height * 0.2f))
            up()
        }
        compose.waitUntil(5_000) { marks.size == 1 }
        val first = marks.single() as ShapeMark
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            val from = center - Offset(width * 0.1f, height * 0.1f)
            down(from)
            moveTo(center + Offset(width * 0.1f, height * 0.1f))
            up()
        }
        compose.waitUntil(5_000) { marks.size == 2 }
        assertEquals(first.frame, (marks.first() as ShapeMark).frame)
    }

    @Test fun aTapOnASelectedShortTextEditsIt() {
        show()
        compose.onNodeWithTag("editor-mark-mode-TEXT").performClick()
        compose.onNodeWithTag("editor-text-field").performTextInput("OK")
        compose.onNodeWithTag("editor-text-ok").performClick()
        compose.waitUntil(5_000) { marks.size == 1 }
        compose.waitUntil(5_000) {
            compose.onNodeWithTag("editor-markup-overlay").fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("OK") }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(center) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("editor-text-field").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("editor-text-field").assertExists()
    }

    @Test fun anArrowIsHeldByItsEnd() {
        show()
        compose.onNodeWithTag("editor-mark-mode-ARROW").performClick()
        compose.onNodeWithTag("editor-mark-mode-ARROW").performClick()
        compose.waitUntil(5_000) { marks.size == 1 }
        val arrow = marks.single() as LineMark
        val node = compose.onNodeWithTag("editor-markup-overlay").fetchSemanticsNode()
        val width = node.size.width.toFloat()
        val end = screenPoint(arrow.end.x, arrow.end.y)
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            down(end)
            moveTo(end + Offset(width * 0.15f, 0f))
            up()
        }
        compose.waitUntil(5_000) { (marks.single() as LineMark).end != arrow.end }
        val held = marks.single() as LineMark
        assertTrue("end moved", held.end != arrow.end)
        assertEquals(arrow.start, held.start)
    }

    @Test fun withTheTextToolATapPutsTheTextThere() {
        show()
        compose.onNodeWithTag("editor-mark-mode-TEXT").performClick()
        compose.onNodeWithTag("editor-text-field").performTextInput("First")
        compose.onNodeWithTag("editor-text-ok").performClick()
        compose.waitUntil(5_000) { marks.size == 1 }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(center - Offset(width * 0.45f, 0f)) }
        compose.waitForIdle()
        assertTrue("the tap ended the selection", compose.onAllNodesWithTag("editor-mark-edit-text").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput { click(center - Offset(width * 0.25f, 0f)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("editor-text-field").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("editor-text-field").performTextInput("Hi")
        compose.onNodeWithTag("editor-text-ok").performClick()
        compose.waitUntil(5_000) { marks.size == 2 }
        val first = marks.first() as TextMark
        val second = marks.last() as TextMark
        assertTrue("second is further left", second.center.x < first.center.x)
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun openItems(arabic: Boolean = false, vararg ids: Long) {
        more(R.string.editor_mark_items, arabic)
        compose.waitUntil(5_000) {
            ids.all { compose.onAllNodesWithTag("editor-mark-item-thumb-$it", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
        for (id in ids) {
            val row = bounds("editor-mark-item-$id")
            val thumb = bounds("editor-mark-item-thumb-$id")
            assertTrue("thumbnail $id $thumb in $row", thumb.top >= row.top && thumb.bottom <= row.bottom && thumb.width > 0f)
        }
    }

    private fun inks(id: Long): Pair<Int, Int> {
        val map = compose.onNodeWithTag("editor-mark-item-thumb-$id", useUnmergedTree = true).captureToImage().toPixelMap()
        var blue = 0
        var red = 0
        for (y in 0 until map.height) for (x in 0 until map.width) {
            val c = map[x, y]
            if (c.blue > 0.7f && c.red < 0.4f) blue++
            if (c.red > 0.7f && c.blue < 0.4f) red++
        }
        return blue to red
    }

    @Test fun theItemsListShowsEachItemsOwnPictureAndReorderingKeepsItWithItsItem() {
        show()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-mark-colour-BLUE").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-mark-mode-ELLIPSE").performClick()
        compose.onNodeWithTag("editor-mark-colour-RED").performScrollTo().performClick()
        compose.onNodeWithTag("editor-mark-mode-ELLIPSE").performClick()
        compose.waitForIdle()
        assertEquals(listOf(MarkColour.BLUE.argb, MarkColour.RED.argb), marks.map { it.color })
        fun assertPictures() {
            val (blueOfFirst, redOfFirst) = inks(1)
            val (blueOfSecond, redOfSecond) = inks(2)
            assertTrue("rectangle $blueOfFirst blue, $redOfFirst red", blueOfFirst > 50 && redOfFirst == 0)
            assertTrue("ellipse $blueOfSecond blue, $redOfSecond red", redOfSecond > 50 && blueOfSecond == 0)
        }
        openItems(false, 1, 2)
        assertTrue("the topmost is first", bounds("editor-mark-item-2").top < bounds("editor-mark-item-1").top)
        assertTrue("picture before name", bounds("editor-mark-item-thumb-1").left < bounds("editor-mark-item-1").center.x)
        assertPictures()
        compose.onNodeWithTag("editor-mark-items-close").performClick()
        more(R.string.editor_mark_backward)
        assertEquals(listOf(2L, 1L), marks.map { it.id })
        openItems(false, 1, 2)
        assertTrue("the order changed", bounds("editor-mark-item-1").top < bounds("editor-mark-item-2").top)
        assertPictures()
        compose.onNodeWithTag("editor-mark-item-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-mark-item-list").assertDoesNotExist()
        compose.onNodeWithTag("editor-mark-delete").performClick()
        compose.waitForIdle()
        assertEquals("the chosen item was selected", listOf(2L), marks.map { it.id })
    }

    @Test fun inArabicATextHasItsPictureInTheItemsList() {
        show(arabic = true)
        compose.onNodeWithTag("editor-mark-mode-TEXT").performClick()
        compose.onNodeWithTag("editor-text-field").performTextInput("مرحبا")
        compose.onNodeWithTag("editor-text-ok").performClick()
        compose.waitUntil(5_000) { marks.isNotEmpty() }
        compose.waitForIdle()
        openItems(true, 1)
        val map = compose.onNodeWithTag("editor-mark-item-thumb-1", useUnmergedTree = true).captureToImage().toPixelMap()
        var red = 0
        for (y in 0 until map.height) for (x in 0 until map.width) if (map[x, y].red > 0.7f && map[x, y].blue < 0.4f) red++
        assertTrue("text ink $red", red > 50)
    }

    private fun pick(emoji: String) {
        fun find(view: View): View? = when {
            view.hasOnClickListeners() && view.contentDescription?.toString().orEmpty().let { it == emoji || it.startsWith("$emoji ") } -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        compose.waitUntil(10_000) {
            var clicked = false
            runCatching {
                onView(isAssignableFrom(EmojiPickerView::class.java)).perform(object : ViewAction {
                    override fun getConstraints() = isAssignableFrom(EmojiPickerView::class.java)
                    override fun getDescription() = "pick $emoji"
                    override fun perform(controller: UiController, view: View) {
                        clicked = find(view)?.performClick() == true
                    }
                })
            }
            clicked
        }
    }

    private fun pickerShown() = compose.onAllNodesWithTag("editor-emoji-picker").fetchSemanticsNodes().isNotEmpty()

    private fun bodyOf(mark: TextMark) = checkNotNull(runBlocking { model.contents.read(mark.body) }?.let(MarkTextBody::decode))

    @Test fun theEmojiToolOpensThePickerAPickPlacesASelectedItemAndUndoRemovesIt() {
        show()
        compose.onNodeWithTag("editor-mark-mode-PICTURE").assertDoesNotExist()
        assertTarget("editor-mark-mode-EMOJI")
        compose.onNodeWithTag("editor-mark-mode-EMOJI").performClick()
        compose.waitUntil(5_000) { pickerShown() }
        pick("😀")
        compose.waitUntil(5_000) { marks.size == 1 }
        compose.waitUntil(5_000) { !pickerShown() }
        val emoji = marks.single() as TextMark
        assertEquals("😀", bodyOf(emoji).text)
        assertEquals(MarkFont.SANS.key, emoji.font)
        assertEquals(TextLook.PLAIN, emoji.look)
        assertEquals(MarkupEdits.EMOJI_SIZE, emoji.size, 0f)
        assertEquals(200f, emoji.center.x, 0.5f)
        assertEquals(150f, emoji.center.y, 0.5f)
        compose.waitUntil(5_000) {
            compose.onNodeWithTag("editor-markup-overlay").fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("😀") }
        }
        listOf("editor-mark-delete", "editor-mark-edit-text", "editor-mark-more").forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithTag("editor-mark-mode-PEN").assertIsSelected()
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            down(center)
            moveTo(center + Offset(width * 0.2f, 0f))
            up()
        }
        compose.waitUntil(5_000) { (marks.single() as TextMark).center.x > 230f }
        assertEquals("a drag moved the emoji and drew nothing", 1, marks.size)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertEquals(emoji, marks.single())
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertTrue("one undo step removes it", marks.isEmpty())

        compose.onNodeWithTag("editor-mark-mode-EMOJI").performClick()
        compose.waitUntil(5_000) { pickerShown() }
        Espresso.pressBack()
        compose.waitUntil(5_000) { !pickerShown() }
        assertTrue(marks.isEmpty())
        compose.onNodeWithTag("editor-mark-mode-EMOJI").performClick()
        compose.waitUntil(5_000) { pickerShown() }
        pick("😂")
        compose.waitUntil(5_000) { marks.size == 1 }
        assertEquals("😂", bodyOf(marks.single() as TextMark).text)
        compose.waitUntil(5_000) { !pickerShown() }
        compose.waitForIdle()
        openItems(false, 1)
        val map = compose.onNodeWithTag("editor-mark-item-thumb-1", useUnmergedTree = true).captureToImage().toPixelMap()
        var yellow = 0
        for (y in 0 until map.height) for (x in 0 until map.width) if (map[x, y].red > 0.8f && map[x, y].green > 0.6f && map[x, y].blue < 0.4f) yellow++
        assertTrue("the emoji's own colour in its picture: $yellow", yellow > 50)
    }

    @Test fun inArabicTheEmojiButtonIsNamedAndAPickedEmojiIsPlaced() {
        show(arabic = true)
        compose.onNodeWithTag("editor-mark-mode-EMOJI").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("رموز تعبيرية")))
        compose.onNodeWithTag("editor-mark-mode-EMOJI").performClick()
        compose.waitUntil(5_000) { pickerShown() }
        pick("😄")
        compose.waitUntil(5_000) { marks.size == 1 }
        val body = bodyOf(marks.single() as TextMark)
        assertEquals("😄", body.text)
        assertEquals("ar", body.locale)
    }

    private fun redPicture(): StoredPicture {
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return StoredPicture(out.toByteArray(), PixelSize(80, 40))
    }

    @Test fun pictureAsksForAnImageAndAResultPlacesASelectedItemThatKeepsItsProportions() {
        var asked = 0
        var answer: PictureFailure? = null
        val chosen = Uri.parse("content://media/external/images/media/9")
        show(picker = { asked++ }, pictures = { uri, _ -> if (uri == chosen && answer == null) redPicture().right() else (answer ?: PictureFailure.UNREADABLE).left() })
        (MarkupMode.entries.map { it.name } + listOf("EMOJI", "PICTURE")).forEach { assertTarget("editor-mark-mode-$it") }
        compose.onNodeWithTag("editor-mark-mode-PICTURE").performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        assertTrue("asking places nothing, so a cancelled choice changes nothing", marks.isEmpty() && !model.state.value.canUndo)
        compose.runOnIdle { model.addPicture(chosen) }
        compose.waitUntil(5_000) { marks.size == 1 }
        val placed = marks.single() as PictureMark
        assertEquals(com.mudlej.mjgallery.media.edit.ImageRect(140f, 120f, 260f, 180f), placed.frame)
        assertEquals(PixelSize(80, 40), placed.pixels)
        compose.waitUntil(5_000) {
            compose.onNodeWithTag("editor-markup-overlay").fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("Picture 1") }
        }
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertTrue("placing is one undo step", marks.isEmpty() && !model.state.value.canUndo)
        compose.runOnIdle { model.redo() }
        compose.waitForIdle()
        assertEquals(placed, marks.single())
        listOf("editor-mark-delete", "editor-mark-more").forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithTag("editor-mark-width-THIN").assertDoesNotExist()
        compose.onNodeWithTag("editor-mark-colour-BLUE").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("editor-mark-mode-PEN").assertIsSelected()
        val corner = screenPoint(260f, 180f)
        val pull = screenPoint(320f, 190f) - corner
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            down(corner)
            moveTo(corner + pull * 0.5f)
            moveTo(corner + pull)
            up()
        }
        compose.waitUntil(5_000) { (marks.single() as PictureMark).frame != placed.frame }
        val larger = (marks.single() as PictureMark).frame
        assertEquals(140f, larger.left, 0.01f)
        assertEquals(120f, larger.top, 0.01f)
        assertEquals(320f, larger.right, 3f)
        assertEquals(2f, larger.width / larger.height, 1e-3f)
        compose.onNodeWithTag("editor-markup-overlay").performTouchInput {
            down(screenPoint(200f, 150f))
            moveTo(screenPoint(215f, 160f))
            moveTo(screenPoint(230f, 170f))
            up()
        }
        compose.waitUntil(5_000) { (marks.single() as PictureMark).frame.left > 150f }
        val moved = (marks.single() as PictureMark).frame
        assertEquals(larger.width, moved.width, 1e-3f)
        assertEquals(larger.height, moved.height, 1e-3f)
        assertEquals("a drag moved the picture and drew nothing", 1, marks.size)
        more(R.string.editor_mark_place)
        compose.onNodeWithTag("editor-mark-across-RIGHT").performSemanticsAction(SemanticsActions.SetProgress) { it(moved.right - moved.width / 2) }
        compose.waitForIdle()
        val halved = (marks.single() as PictureMark).frame
        assertEquals(moved.width / 2, halved.width, 0.01f)
        assertEquals(2f, halved.width / halved.height, 1e-3f)
        compose.onNodeWithTag("editor-mark-done").performClick()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.onNodeWithTag("editor-mark-mode-RECTANGLE").performClick()
        compose.waitUntil(5_000) { marks.size == 2 }
        more(R.string.editor_mark_backward)
        assertEquals(listOf(2L, 1L), marks.map { it.id })
        openItems(false, 1, 2)
        compose.onNodeWithText("Picture 2").assertExists()
        assertTrue("the picture is on top", bounds("editor-mark-item-1").top < bounds("editor-mark-item-2").top)
        val (_, red) = inks(1)
        assertTrue("the picture's own pixels in the list: $red", red > 200)
        compose.onNodeWithTag("editor-mark-item-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-mark-delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf(2L), marks.map { it.id })
        var steps = 0
        while (model.state.value.canUndo && steps++ < 20) compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        assertTrue(marks.isEmpty())

        answer = PictureFailure.NO_ROOM
        compose.runOnIdle { model.addPicture(chosen) }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText(compose.activity.getString(R.string.editor_picture_room))).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(marks.isEmpty())
    }

    @Test fun inArabicThePictureButtonIsNamedAndComesAfterEmoji() {
        show(arabic = true, picker = {})
        compose.onNodeWithTag("editor-mark-mode-PICTURE").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("صورة")))
        assertTrue("after Emoji in reading order", left("editor-mark-mode-PICTURE") < left("editor-mark-mode-EMOJI"))
    }
}
