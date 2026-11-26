package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.LookChoice
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorLooksScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel
    private var strips = 0

    private inner class LooksEngine(private val inner: StillEditEngine = DeviceEngine(deviceSource())) : StillEditEngine by inner {
        override suspend fun open(item: EditSubject, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession> =
            inner.open(item, maxPreviewWidth, maxPreviewHeight).map { session ->
                object : StillEditSession by session {
                    override suspend fun renderLooks(recipe: EditRecipe, looks: List<EditRecipe>, side: Int): List<Bitmap> {
                        strips++
                        return looks.indices.map { Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(it * 8, 90, 160)) } }
                    }
                }
            }
    }

    private fun show(arabic: Boolean = false) {
        model = EditorViewModel(SavedStateHandle(), LooksEngine(), DeviceCoordinator(), DeviceMutations)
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

    private fun recipe() = checkNotNull(model.state.value.recipe)

    private fun tab(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()

    private fun look(id: String) = compose.onNodeWithTag("editor-looks").performScrollToNode(hasTestTag("editor-look-$id"))
        .let { compose.onNodeWithTag("editor-look-$id") }

    private fun strength() = withoutBidiControls(compose.onNodeWithTag("editor-look-strength-value", useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

    @Test fun aLookIsChosenInOneStepItsStrengthStepsAndAMovedSliderUnmarksIt() {
        show()
        val tabLeft = { name: String ->
            compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("editor-tools"))).fetchSemanticsNode().boundsInRoot.left
        }
        assertTrue("Crop, Looks, Light", tabLeft("Crop") < tabLeft("Looks") && tabLeft("Looks") < tabLeft("Light"))
        tab("Looks")
        compose.waitForIdle()
        compose.waitUntil(5_000) { model.lookThumbnails.strip.value != null }
        assertEquals(1, strips)
        look("none").assertIsSelected()
        compose.onNodeWithTag("editor-look-strength-hint").assertIsDisplayed()
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        val touch = look("none").fetchSemanticsNode().touchBoundsInRoot
        assertTrue("$touch", touch.width >= target && touch.height >= target)
        look("none").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        look("warm").assert(hasText("Warm")).assertIsNotSelected().performClick()
        compose.waitForIdle()
        look("warm").assertIsSelected()
        look("none").assertIsNotSelected()
        val warm = checkNotNull(Looks.byId("warm"))
        assertEquals(warm.tone(100), recipe().tone)
        assertEquals("100%", strength())
        compose.onNode(hasTestTag("editor-look-strength-minus") and hasContentDescription("Strength down one step")).performClick()
        compose.waitForIdle()
        assertEquals("99%", strength())
        compose.onNodeWithTag("editor-look-strength-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        assertEquals("40%", strength())
        assertEquals(warm.tone(40), recipe().tone)
        look("film").performClick()
        compose.waitForIdle()
        val film = checkNotNull(Looks.byId("film"))
        assertEquals(LookChoice(film, 100), Looks.match(recipe()))
        assertTrue(recipe().finish.grainSeed != 0L)
        tab("Light")
        compose.onNodeWithTag("editor-tone-EXPOSURE-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
        compose.waitForIdle()
        tab("Looks")
        compose.waitForIdle()
        look("film").assertIsNotSelected()
        compose.onNodeWithTag("editor-look-strength-hint").assertIsDisplayed()
        assertEquals(1, strips)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        look("film").assertIsSelected()
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        look("warm").assertIsSelected()
        assertEquals("40%", strength())
        val seen = mutableListOf<String>()
        while (model.state.value.canUndo && seen.size < 10) {
            compose.runOnIdle { model.undo() }
            seen += "${recipe().tone} ${recipe().finish}"
        }
        compose.waitForIdle()
        look("none").assertIsSelected()
        assertEquals(seen.joinToString("\n"), 2, seen.size)
    }

    @Test fun choosingALookIsOneUndoStep() {
        show()
        tab("Looks")
        compose.waitForIdle()
        look("golden").performClick()
        compose.waitForIdle()
        look("golden").assertIsSelected()
        assertTrue(model.state.value.canUndo)
        compose.runOnIdle { model.undo() }
        compose.waitForIdle()
        look("none").assertIsSelected()
        assertEquals(false, model.state.value.canUndo)
        compose.runOnIdle { model.redo() }
        compose.waitForIdle()
        look("golden").assertIsSelected()
        assertEquals(checkNotNull(Looks.byId("golden")).tone(100), recipe().tone)
    }

    @Test fun theStripStartsOnTheRightInArabicAndNamesEachLook() {
        show(arabic = true)
        tab("الأنماط")
        compose.waitForIdle()
        val left = { id: String -> compose.onNodeWithTag("editor-look-$id").fetchSemanticsNode().boundsInRoot.left }
        assertTrue("None at the start side", left("none") > left("vivid"))
        look("vivid").assert(hasText("زاهٍ")).performClick()
        compose.waitForIdle()
        look("vivid").assertIsSelected()
        assertEquals(java.text.NumberFormat.getPercentInstance(Locale.forLanguageTag("ar")).format(1.0), strength())
        val plus = compose.onNode(hasTestTag("editor-look-strength-plus") and hasContentDescription("الشدّة خطوة إلى الأعلى"))
        val minus = compose.onNodeWithTag("editor-look-strength-minus")
        assertTrue("plus on the left in Arabic", plus.fetchSemanticsNode().boundsInRoot.left < minus.fetchSemanticsNode().boundsInRoot.left)
        look("mono_dark").assert(hasText("أحادي داكن")).performClick()
        compose.waitForIdle()
        assertEquals(-100, recipe().tone.saturation)
    }
}
