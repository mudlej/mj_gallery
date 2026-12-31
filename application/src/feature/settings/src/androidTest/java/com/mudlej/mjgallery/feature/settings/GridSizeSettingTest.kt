package com.mudlej.mjgallery.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.preferences.GridSetting
import com.mudlej.mjgallery.preferences.MediaGridSurface
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GridSizeSettingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun narrowColumnsStopAtWhatFitsAndAHigherSavedNumberIsKeptUntilTheSliderMoves() {
        val saved = CopyOnWriteArrayList<GridSetting>()
        compose.setContent {
            MjGalleryTheme {
                GridSizeSection("Photos in albums", GridSetting(MediaGridSurface.ALBUM_CONTENT, 10, null), true, saved::add,
                    MjGroupPosition.SINGLE, narrowWidthDp = 393)
            }
        }
        val narrow = compose.activity.getString(R.string.settings_grid_narrow)
        val done = compose.activity.getString(R.string.settings_done)
        compose.onNodeWithText("7", substring = true).assertExists()
        compose.onNodeWithText("Photos in albums").performClick()
        compose.onNode(hasContentDescription("$narrow, 7", substring = true)).assertExists()
        compose.onNodeWithText(done).performClick()
        compose.runOnIdle { assertEquals(emptyList<GridSetting>(), saved) }

        compose.onNodeWithText("Photos in albums").performClick()
        compose.onNode(hasContentDescription(narrow, substring = true))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        compose.onNode(hasContentDescription(narrow, substring = true))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        compose.onNodeWithText(done).performClick()
        compose.runOnIdle { assertEquals(listOf(GridSetting(MediaGridSurface.ALBUM_CONTENT, 7, null)), saved) }
    }
}
