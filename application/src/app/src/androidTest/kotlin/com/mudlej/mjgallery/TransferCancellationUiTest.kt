package com.mudlej.mjgallery

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import arrow.core.Either
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.browse.MediaTransferBar
import com.mudlej.mjgallery.feature.browse.MediaTransferFeedback
import com.mudlej.mjgallery.feature.browse.MediaTransferViewModel
import com.mudlej.mjgallery.library.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class TransferCancellationUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun unresolvedCancellationRequiresReviewAndExplicitDismissal() = checkCancellation(TransferFailure.UNAVAILABLE)
    @Test fun copiedOnlyCancellationRequiresReviewAndExplicitDismissal() = checkCancellation(TransferFailure.COPIED_ONLY)

    private fun checkCancellation(failure: TransferFailure) {
        val coordinator = CancelledTransfer(failure)
        val factory = viewModelFactory { initializer { MediaTransferViewModel(coordinator, SavedStateHandle()) } }
        compose.setContent {
            val model = viewModel<MediaTransferViewModel>(factory = factory)
            MjGalleryTheme {
                MediaTransferBar(model, destination = null)
                MediaTransferFeedback(model)
            }
        }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("transfer-bar").assertIsDisplayed()
        compose.onNodeWithText("Review").assertIsDisplayed()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("cancelled-photo.jpg").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Continue").assertDoesNotExist()
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(TransferPhase.CANCELLED, coordinator.state.value?.phase)
            assertEquals(failure, coordinator.state.value?.items?.single()?.failure)
            assertNotNull(coordinator.state.value)
            assertEquals(0, coordinator.dismissals)
        }
        compose.onNodeWithText("Dismiss").performClick()
        compose.onNodeWithTag("transfer-bar").assertDoesNotExist()
        compose.runOnIdle {
            assertNull(coordinator.state.value)
            assertEquals(1, coordinator.dismissals)
        }
    }

    private class CancelledTransfer(private val failure: TransferFailure) : MediaTransferCoordinator {
        val state = MutableStateFlow<MediaTransfer?>(MediaTransfer(
            id = "cancelled-transfer", kind = TransferKind.MOVE, phase = TransferPhase.RUNNING,
            destination = null, browsing = null, openPicker = false,
            items = listOf(TransferItem(
                key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()),
                name = "cancelled-photo.jpg", complete = false, alreadyHere = false, failure = null,
            )),
        ))
        var dismissals = 0
        override val observationFailure = MutableStateFlow<MutationFailure?>(null)
        override fun observe() = state
        override suspend fun cancel(id: String) {
            val operation = checkNotNull(state.value)
            check(operation.id == id)
            state.value = operation.copy(phase = TransferPhase.CANCELLED, needsReview = true,
                items = operation.items.map { it.copy(failure = failure) })
        }
        override suspend fun dismiss(id: String) {
            check(state.value?.id == id)
            dismissals++
            state.value = null
        }
        override fun start(scope: CoroutineScope) = Unit
        override fun setForeground(foreground: Boolean) = Unit
        override fun retryObservation() = Unit
        override suspend fun begin(kind: TransferKind, items: List<MediaTile>): Either<TransferFailure, String> = error("Unexpected begin")
        override suspend fun browse(id: String, folder: FolderId?) = Unit
        override suspend fun pickerOpened(id: String) = Unit
        override suspend fun submit(id: String, destination: FolderId): Either<TransferFailure, Unit> = error("Unexpected submit")
        override suspend fun retry(id: String, availableOnly: Boolean): Either<TransferFailure, Unit> = error("Cancelled work cannot retry")
        override suspend fun claimConsent(id: String): Either<TransferFailure, TransferConsent?> = error("Unexpected consent")
        override suspend fun abandonConsent(id: String, token: String) = Unit
        override fun consentResult(id: String, token: String, granted: Boolean) = error("Unexpected consent result")
    }
}
