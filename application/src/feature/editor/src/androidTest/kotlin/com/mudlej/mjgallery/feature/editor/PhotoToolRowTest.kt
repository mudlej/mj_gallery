package com.mudlej.mjgallery.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PhotoToolRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(count: Int, selected: Int, direction: LayoutDirection = LayoutDirection.Ltr) {
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(Modifier.width(360.dp).testTag("box")) {
                        var chosen by remember { mutableIntStateOf(selected) }
                        PhotoToolRow(List(count) { ToolTab("Tool ${it + 1}", Icons.Outlined.Crop) }, chosen) { chosen = it }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun threeToolsShareTheWidthLikeAFixedRow() {
        show(3, 1)
        val width = compose.onNodeWithTag("box").fetchSemanticsNode().boundsInRoot.width
        val tabs = (1..3).map { compose.onNodeWithText("Tool $it").fetchSemanticsNode().boundsInRoot }
        tabs.forEach { assertTrue("${it.width} of $width", abs(it.width - width / 3) <= 2f) }
        assertTrue(tabs[0].left < tabs[1].left && tabs[1].left < tabs[2].left)
        compose.onNodeWithText("Tool 2").assertIsSelected()
        val info = compose.onNodeWithTag("editor-tools").fetchSemanticsNode().config[SemanticsProperties.CollectionInfo]
        assertEquals(3, info.columnCount)
    }

    @Test fun eightToolsAreAllShownAtOnce() {
        show(8, 7)
        (1..8).forEach { compose.onNodeWithText("Tool $it").assertIsDisplayed() }
        compose.onNodeWithText("Tool 8").assertIsSelected()
        compose.onNodeWithText("Tool 7").performClick()
        compose.onNodeWithText("Tool 7").assertIsSelected()
        val item = compose.onNodeWithText("Tool 7").fetchSemanticsNode().config[SemanticsProperties.CollectionItemInfo]
        assertEquals(6, item.columnIndex)
        val target = with(compose.density) { 44.dp.toPx() }
        assertTrue(compose.onNodeWithText("Tool 7").fetchSemanticsNode().boundsInRoot.width >= target)
    }

    @Test fun moreToolsThanFitScrollAndTheChosenOneIsInView() {
        show(12, 11)
        compose.onNodeWithText("Tool 12").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Tool 1").assertIsNotDisplayed()
    }

    @Test fun inArabicTheRowMirrorsAndStartsOnTheRight() {
        show(8, 0, LayoutDirection.Rtl)
        val box = compose.onNodeWithTag("box").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithText("Tool 1").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Tool 2").fetchSemanticsNode().boundsInRoot
        assertTrue("first ${first.right} at the right edge ${box.right}", abs(first.right - box.right) <= 2f)
        assertTrue(second.right <= first.left + 2f)
    }
}
