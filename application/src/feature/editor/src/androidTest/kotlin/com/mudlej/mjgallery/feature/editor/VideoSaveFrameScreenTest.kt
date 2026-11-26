package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.FrameDate
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StagedFrame
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoSaveFrameScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var model: VideoEditorViewModel
    private val coordinator = FrameCoordinator()

    private fun show(arabic: Boolean = false, hdr: Boolean = false) {
        val engine = FrameEngine(DeviceVideoEngine(deviceVideoSource()), hdr)
        model = VideoEditorViewModel(SavedStateHandle(), engine, coordinator, DeviceMutations)
        compose.runOnIdle { model.open(deviceVideoTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) Arabic { VideoEditorRoute(model) {} } else VideoEditorRoute(model) {}
            }
        }
        compose.waitUntil(5_000) { model.state.value.load == EditorLoad.Ready }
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

    private fun button() = compose.onNodeWithTag("editor-save-frame")

    @Test fun saveFrameIsALabelledTargetThatKeepsTheEditorOpenAndConfirms() {
        show()
        button().performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNode(hasText("Save frame")).assertIsDisplayed()
        val bounds = button().fetchSemanticsNode().boundsInRoot
        with(compose.density) { assertTrue("height ${bounds.height.toDp()}", bounds.height.toDp() >= 48.dp) }
        button().performClick()
        compose.waitUntil(5_000) { coordinator.requests.isNotEmpty() && !model.state.value.frameSaving }
        compose.onNodeWithText("Frame saved as a photo in the MJ Gallery album").assertIsDisplayed()
        assertNull(model.state.value.exit)
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.SAVE_COPY, request.mode)
        assertEquals("VID_8_0m01s000.jpg", request.frame?.name)
        assertEquals(MediaKind.IMAGE, request.outputKind)
        button().assertIsEnabled()
    }

    @Test fun anHdrFrameSaysItIsAStandardPhoto() {
        show(hdr = true)
        button().performScrollTo().performClick()
        compose.waitUntil(5_000) { coordinator.requests.isNotEmpty() && !model.state.value.frameSaving }
        compose.onNodeWithText("Frame saved as a standard photo. The extra HDR brightness is not kept.").assertIsDisplayed()
    }

    @Test fun inArabicTheButtonIsLabelledAndSitsOnTheStartSide() {
        show(arabic = true)
        button().performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("حفظ الإطار")).assertIsDisplayed()
        val bounds = button().fetchSemanticsNode().boundsInRoot
        val width = compose.onNodeWithTag("editor-timeline").fetchSemanticsNode().boundsInRoot
        assertTrue("button $bounds within $width", bounds.center.x < width.center.x)
        button().performClick()
        compose.waitUntil(5_000) { coordinator.requests.isNotEmpty() && !model.state.value.frameSaving }
        compose.onNodeWithText("حُفظ الإطار كصورة في ألبوم MJ Gallery").assertIsDisplayed()
    }

    private class FrameEngine(private val video: DeviceVideoEngine, private val hdr: Boolean) : VideoEditEngine by video {
        override suspend fun exportFrame(subject: EditSubject, recipe: EditRecipe, frameUs: Long): Either<EditError, StagedFrame> {
            val file = File.createTempFile("frame", ".jpg").apply { writeBytes(ByteArray(16)) }
            return StagedFrame(StagedEdit(file, "image/jpeg", "jpg", 1920, 1080, 16, "abc", EditMetadataPolicy.KEEP),
                "VID_8_0m01s000.jpg", FrameDate(1_000L, 1_000L, 0L), hdr, false).right()
        }
    }

    private class FrameCoordinator : EditCommitCoordinator {
        val requests: MutableList<EditCommitRequest> = Collections.synchronizedList(mutableListOf())
        private val id = OperationId.create(UUID.randomUUID().toString()).getOrNull()!!
        override fun start(scope: CoroutineScope) = Unit
        override suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender> = EditCommitFailure.WRITE_DENIED.left()
        override suspend fun replaceMode(source: MediaTile, outputMimeType: String): Either<EditCommitFailure, EditCommitMode> =
            EditCommitFailure.WRITE_DENIED.left()
        override suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId> {
            requests += request
            return id.right()
        }
        override fun observe(id: OperationId): Flow<EditCommit?> = flowOf(EditCommit(id, EditCommitMode.SAVE_COPY, EditCommitPhase.DONE,
            null, "VID_8_0m01s000.jpg", MediaKey.create("external_primary", MediaKind.IMAGE, 99).getOrNull()))
        override fun interrupted(): Flow<List<EditCommit>> = emptyFlow()
        override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> = EditCommitFailure.WRITE_DENIED.left()
        override suspend fun acknowledge(id: OperationId) = Unit
    }
}
