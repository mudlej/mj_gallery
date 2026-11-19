package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjActionBar
import com.mudlej.mjgallery.design.MjBarAction
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjIconGlyph
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfirmationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unhideAsksWithTheCountAndOnlyConfirmUnhides() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MjGalleryTheme { UnhideConfirmation(3, onDismiss = { dismissed++ }) { confirmed++ } }
        }
        compose.onNodeWithText("Unhide 3 items?").assertIsDisplayed()
        compose.onNodeWithText("They show again in the Timeline and their albums.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0 to 1, confirmed to dismissed)
        compose.onNodeWithTag("unhide-confirm").performClick()
        assertEquals(1 to 1, confirmed to dismissed)
    }

    @Test
    fun arabicUnhideHasEveryPluralForm() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) })
        val titles = listOf(0, 1, 2, 3, 11, 100).map { arabic.resources.getQuantityString(R.plurals.browse_confirm_unhide_title, it, it.toString()) }
        assertEquals("هل تريد إظهار عنصرين؟", titles[2])
        assertEquals(6, titles.toSet().size)
    }

    @Test
    fun actionBarShowsLabelsAndHonoursDisabledActions() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            MjGalleryTheme {
                MjActionBar(listOf(
                    MjBarAction(MjIconGlyph.RESTORE, "Restore", testTag = "restore") { clicks += "restore" },
                    MjBarAction(MjIconGlyph.DELETE_FOREVER, "Delete forever", enabled = false, destructive = true,
                        testTag = "delete") { clicks += "delete" },
                ))
            }
        }
        compose.onNodeWithText("Restore").assertIsDisplayed()
        compose.onNodeWithText("Delete forever").assertIsDisplayed()
        compose.onNodeWithTag("restore").assertHasClickAction().performClick()
        compose.onNodeWithTag("delete").assertIsNotEnabled().performClick()
        assertEquals(listOf("restore"), clicks)
    }
}
