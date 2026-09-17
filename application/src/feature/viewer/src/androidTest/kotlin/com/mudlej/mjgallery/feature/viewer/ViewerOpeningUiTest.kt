package com.mudlej.mjgallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ViewerOpeningUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
        "still.jpg", "image/jpeg", 1920, 1080, 0, 1, 1, 3, 1024)
    private val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), source)
    private val images = Previews()
    private val model = ViewerOpeningViewModel(images)
    private val launches = mutableListOf<ViewerLaunch>()

    @After fun cleanup() {
        compose.runOnIdle {
            model.cancel()
            images.pending.forEach { it.complete(ViewerMediaFailure.UNAVAILABLE.left()) }
        }
    }

    @Test fun pendingStillLeavesBrowserVisibleWithoutDialogAndBackCancelsBeforeLateSuccess() {
        showBrowser()
        compose.onNodeWithText("Open still").performClick()
        compose.onNodeWithText("Browser").assertIsDisplayed()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.runOnIdle {
            assertEquals(1, images.pending.size)
            assertTrue(launches.isEmpty())
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.runOnIdle {
            assertFalse(compose.activity.isFinishing)
            images.pending.single().complete(frame().right())
        }
        compose.runOnIdle { assertTrue(launches.isEmpty()) }
        compose.onNodeWithText("Browser").assertIsDisplayed()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test fun onlyFailureShowsRecoveryAndRetryMustPrepareFitBeforeLaunching() {
        showBrowser()
        compose.onNodeWithText("Open still").performClick()
        compose.runOnIdle { images.pending[0].complete(ViewerMediaFailure.UNAVAILABLE.left()) }
        compose.onNodeWithText(compose.activity.getString(R.string.viewer_load_failed)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.viewer_retry)).performClick()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithText("Browser").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(launches.isEmpty())
            assertEquals(2, images.pending.size)
            images.pending[1].complete(frame().right())
        }
        compose.runOnIdle {
            assertEquals(request, launches.single().request)
            assertEquals("fit-handoff", launches.single().handoffId)
        }
    }

    private fun showBrowser() {
        compose.runOnIdle { model.setForeground(true) }
        compose.setContent {
            MaterialTheme {
                Column {
                    Text("Browser")
                    Button(onClick = { model.open(request, 1080, 2400)?.let(launches::add) }) { Text("Open still") }
                }
                ViewerOpening(model) { launches += it }
            }
        }
    }

    private fun frame() = object : ViewerFrame {
        override val source = this@ViewerOpeningUiTest.source
        override fun fits(width: Int, height: Int) = true
    }

    private class Previews : PreviewLoader {
        val pending = mutableListOf<CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>>()
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            val result = CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>().also(pending::add)
            return withContext(NonCancellable) { result.await() }
        }
        override fun offerOpening(frame: ViewerFrame): String = "fit-handoff"
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
