package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorAdjustScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel
    private val restoration by lazy { StateRestorationTester(compose) }

    private fun show(content: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations)
        compose.runOnIdle { model.open(deviceTile()) }
        restoration.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) { content { EditorRoute(model) {} } }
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

    private fun tab(label: String) =
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("editor-tools"))).performScrollTo().performClick()

    private fun part(name: String) = compose.onNodeWithTag("editor-adjust-part-$name")

    private fun open(name: String) {
        part(name).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun cell(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    private fun mark(name: String) = part(name).fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun set(tag: String, value: Float) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.waitForIdle()
    }

    @Test fun theSwitchShowsOnePartsCellsAndEachPartKeepsItsChosenAdjustment() {
        show()
        compose.onAllNodesWithTag("editor-adjust-parts").assertCountEquals(0)
        tab("Adjust")
        compose.waitForIdle()
        compose.onNodeWithTag("editor-adjust-parts").assertIsDisplayed()
        listOf("light" to "Light", "color" to "Color", "detail" to "Detail").forEach { (tag, name) ->
            part(tag).assertIsDisplayed().assert(hasContentDescription(name))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        part("light").assertIsSelected()
        part("color").assertIsNotSelected()
        cell("editor-tone-EXPOSURE").assertIsSelected()
        compose.onAllNodesWithTag("editor-tone-SATURATION").assertCountEquals(0)
        compose.onAllNodesWithTag("editor-detail-fields").assertCountEquals(0)
        cell("editor-tone-CONTRAST").performClick()

        open("color")
        part("color").assertIsSelected()
        part("light").assertIsNotSelected()
        cell("editor-tone-SATURATION").assertIsSelected()
        compose.onAllNodesWithTag("editor-tone-EXPOSURE").assertCountEquals(0)
        compose.onAllNodesWithTag("editor-detail-fields").assertCountEquals(0)
        compose.onNodeWithTag("editor-tone-SATURATION-slider").assertIsDisplayed()
        cell("editor-tone-WARMTH").performClick()

        open("detail")
        part("detail").assertIsSelected()
        cell("editor-detail-SHARPNESS").assertIsSelected()
        compose.onAllNodesWithTag("editor-tone-fields").assertCountEquals(0)
        compose.onNodeWithTag("editor-detail-SHARPNESS-slider").assertIsDisplayed()
        cell("editor-detail-GRAIN").performClick()

        open("light")
        cell("editor-tone-CONTRAST").assertIsSelected()
        compose.onNodeWithTag("editor-tone-CONTRAST-slider").assertIsDisplayed()
        open("color")
        cell("editor-tone-WARMTH").assertIsSelected()

        tab("Crop")
        compose.waitForIdle()
        compose.onAllNodesWithTag("editor-adjust-parts").assertCountEquals(0)
        tab("Adjust")
        compose.waitForIdle()
        part("color").assertIsSelected()
        cell("editor-tone-WARMTH").assertIsSelected()

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        part("color").assertIsSelected()
        cell("editor-tone-WARMTH").assertIsSelected()
        open("detail")
        cell("editor-detail-GRAIN").assertIsSelected()
        open("light")
        cell("editor-tone-CONTRAST").assertIsSelected()
    }

    @Test fun aPartWithAnAdjustmentIsMarkedChangedUntilItIsReset() {
        show()
        tab("Adjust")
        compose.waitForIdle()
        assertEquals(listOf("", "", ""), listOf("light", "color", "detail").map(::mark))
        set("editor-tone-EXPOSURE-slider", 20f)
        assertEquals(listOf("Changed", "", ""), listOf("light", "color", "detail").map(::mark))
        open("detail")
        assertEquals(listOf("Changed", "", ""), listOf("light", "color", "detail").map(::mark))
        cell("editor-detail-VIGNETTE").performClick()
        set("editor-detail-VIGNETTE-slider", -30f)
        assertEquals(listOf("Changed", "", "Changed"), listOf("light", "color", "detail").map(::mark))
        compose.onNodeWithTag("editor-detail-reset").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Changed", "", ""), listOf("light", "color", "detail").map(::mark))
        open("color")
        cell("editor-tone-TINT").performClick()
        set("editor-tone-TINT-slider", 5f)
        assertEquals(listOf("Changed", "Changed", ""), listOf("light", "color", "detail").map(::mark))
        compose.runOnIdle { model.reset() }
        compose.waitForIdle()
        assertEquals(listOf("", "", ""), listOf("light", "color", "detail").map(::mark))
    }

    @Test fun theSwitchKeepsItsTargetsAtALargeFontInANarrowWindow() {
        show { content ->
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                Box(Modifier.width(320.dp).testTag("narrow")) { content() }
            }
        }
        tab("Adjust")
        compose.waitForIdle()
        set("editor-tone-EXPOSURE-slider", 20f)
        val window = compose.onNodeWithTag("narrow").fetchSemanticsNode().boundsInRoot
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("light", "color", "detail").forEach { name ->
            val bounds = part(name).performScrollTo().assertIsDisplayed().fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$name $bounds", bounds.width >= target && bounds.height >= target)
            assertTrue("$name $bounds inside $window", bounds.left >= window.left && bounds.right <= window.right + 1)
        }
        open("detail")
        cell("editor-detail-SHARPNESS").assertIsSelected()
    }

    @Test fun inArabicTheSwitchIsNamedInArabicAndMirrors() {
        show { Arabic(it) }
        tab("ضبط")
        compose.waitForIdle()
        fun left(name: String) = part(name).fetchSemanticsNode().boundsInRoot.left
        assertTrue("Light is at the start, the right", left("light") > left("color") && left("color") > left("detail"))
        part("light").assert(hasContentDescription("الإضاءة")).assertIsSelected()
        part("color").assert(hasContentDescription("الألوان"))
        part("detail").assert(hasContentDescription("التفاصيل"))
        set("editor-tone-EXPOSURE-slider", 20f)
        assertEquals("تم التعديل", mark("light"))
        val target = with(compose.density) { 48.dp.toPx() } - 1f
        listOf("light", "color", "detail").forEach { name ->
            val bounds = part(name).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$name $bounds", bounds.width >= target && bounds.height >= target)
        }
    }
}
