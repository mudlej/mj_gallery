package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommitButtonsTest {
    @get:Rule val compose = createComposeRule()

    private fun show(width: Int, count: Int = 2, direction: LayoutDirection = LayoutDirection.Ltr) {
        compose.setContent {
            MjGalleryTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.width(width.dp)) {
                    CommitButtons {
                        OutlinedButton(onClick = {}, modifier = Modifier.testTag("first")) { Text("Save as copy") }
                        if (count > 1) OutlinedButton(onClick = {}, modifier = Modifier.testTag("second")) { Text("Replace original") }
                    }
                }
                }
            }
        }
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test fun bothFitSoTheyShareARowAtEqualWidth() {
        show(400)
        val first = bounds("first")
        val second = bounds("second")
        assertEquals(first.top, second.top, 0.5f)
        assertEquals(first.width, second.width, 2f)
        assertTrue("$first before $second", first.right < second.left)
    }

    @Test fun rightToLeftPutsTheFirstButtonOnTheRight() {
        show(400, direction = LayoutDirection.Rtl)
        assertTrue(bounds("second").right < bounds("first").left)
    }

    @Test fun aLabelThatDoesNotFitItsHalfStacksBothAtFullWidth() {
        show(220)
        val first = bounds("first")
        val second = bounds("second")
        assertTrue("$first above $second", second.top >= first.bottom)
        assertEquals(first.width, second.width, 1f)
    }

    @Test fun oneButtonTakesTheFullWidth() {
        show(400, count = 1)
        val root = compose.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
        assertTrue("full width $root", root.width > 380 * compose.density.density)
    }
}
