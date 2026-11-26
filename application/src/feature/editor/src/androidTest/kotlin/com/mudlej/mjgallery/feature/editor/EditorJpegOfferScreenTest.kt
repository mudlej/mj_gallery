package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.StillSource
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EditorJpegOfferScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: EditorViewModel
    private val heic = StillSource(400, 300, "image/heic", "image/heic", "heic", emptySet(), jpegOnFailure = true)

    private fun show(arabic: Boolean = false) {
        model = EditorViewModel(SavedStateHandle(), DeviceEngine(heic, EditError(EditFailure.ENCODE_FAILED).left()), DeviceCoordinator(),
            DeviceMutations)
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

    private fun fail(rotate: String) {
        compose.onNode((hasContentDescription(rotate) or hasText(rotate)) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("editor-save-copy").performScrollTo().performClick()
        compose.waitUntil(5_000) { model.state.value.commit is EditorCommitStage.Failed }
        compose.waitForIdle()
    }

    @Test fun aFailedHeicSaveOffersJpegAndTheSheetThenNamesTheConversion() {
        show()
        fail("Rotate right")
        compose.onNodeWithText("The edited image could not be written. The original is unchanged. You can save it as JPEG instead.",
            substring = true).assertIsDisplayed()
        compose.onNodeWithTag("editor-failure-close").assertIsDisplayed()
        compose.onNodeWithTag("editor-save-jpeg").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(StillOutputChoice.JPEG, model.state.value.output)
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        compose.onNodeWithTag("editor-warning-FORMAT_CONVERSION").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This image is saved as JPEG because its format cannot be written.").performScrollTo().assertIsDisplayed()
    }

    @Test fun inArabicTheOfferAndItsButtonAreTranslated() {
        show(arabic = true)
        fail("تدوير لليمين")
        compose.onNodeWithText("يمكنك حفظها بصيغة JPEG بدلًا من ذلك.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("الحفظ بصيغة JPEG").assertIsDisplayed()
        compose.onNodeWithTag("editor-failure-close").performClick()
        compose.waitForIdle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertEquals(StillOutputChoice.PLANNED, model.state.value.output)
    }
}
