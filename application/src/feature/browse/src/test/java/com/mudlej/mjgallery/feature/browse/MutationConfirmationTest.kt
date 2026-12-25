package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.library.*
import com.mudlej.mjgallery.preferences.*
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MutationConfirmationTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    @Test fun `review rules ask for one item unless Trash was opted out, and never skip a subset or a delete`() {
        assertTrue(mutationNeedsReview(MutationAction.TRASH, 1, 0, confirmTrash = true))
        assertTrue(mutationNeedsReview(MutationAction.TRASH, 3, 0, confirmTrash = true))
        assertFalse(mutationNeedsReview(MutationAction.TRASH, 1, 0, confirmTrash = false))
        assertFalse(mutationNeedsReview(MutationAction.TRASH, 3, 0, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.TRASH, 1, 1, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.TRASH, 0, 2, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.RESTORE, 1, 0, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.PERMANENT_DELETE, 1, 0, confirmTrash = false))
        assertTrue(mutationOffersOptOut(MutationAction.TRASH, 1, 0))
        assertTrue(mutationOffersOptOut(MutationAction.TRASH, 4, 0))
        assertFalse(mutationOffersOptOut(MutationAction.TRASH, 1, 1))
        assertFalse(mutationOffersOptOut(MutationAction.RESTORE, 1, 0))
        assertFalse(mutationOffersOptOut(MutationAction.PERMANENT_DELETE, 1, 0))
        assertTrue(mutationIsSimpleReview(MutationAction.TRASH, 1, 0))
        assertTrue(mutationIsSimpleReview(MutationAction.RESTORE, 1, 0))
        assertFalse(mutationIsSimpleReview(MutationAction.PERMANENT_DELETE, 1, 0))
        assertFalse(mutationIsSimpleReview(MutationAction.RESTORE, 2, 0))
        assertFalse(mutationIsSimpleReview(MutationAction.TRASH, 1, 1))
    }

    @Test fun `one item Trash asks with the opt-out and does not accept until confirmed`() = runBlocking {
        val coordinator = ReviewCoordinator()
        val store = ConfirmStore()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), store, PinsRecorder())
        try {
            model.review(MutationAction.TRASH, listOf(tile(1)))
            val review = model.state.value as MediaMutationState.Review
            assertTrue(review.offersOptOut)
            assertFalse(review.dontAskAgain)
            assertEquals(0, coordinator.accepts)
            model.confirm()
            assertEquals(1, coordinator.accepts)
            assertTrue(store.confirmWrites.isEmpty())
        } finally { model.dismiss() }
    }

    @Test fun `ticking the box writes the preference only on confirm`() = runBlocking {
        val coordinator = ReviewCoordinator()
        val store = ConfirmStore()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), store, PinsRecorder())
        try {
            model.review(MutationAction.TRASH, listOf(tile(1), tile(2)))
            model.setDontAskAgain(true)
            assertTrue((model.state.value as MediaMutationState.Review).dontAskAgain)
            model.dismiss()
            assertTrue(store.confirmWrites.isEmpty())
            assertEquals(0, coordinator.accepts)

            model.review(MutationAction.TRASH, listOf(tile(1)))
            assertFalse((model.state.value as MediaMutationState.Review).dontAskAgain)
            model.setDontAskAgain(true)
            model.confirm()
            assertEquals(listOf(false), store.confirmWrites)
            assertEquals(1, coordinator.accepts)
        } finally { model.dismiss() }
    }

    @Test fun `opted out Trash proceeds at once for one or many`() = runBlocking {
        for (count in listOf(1, 3)) {
            val coordinator = ReviewCoordinator()
            val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(confirmTrash = false), PinsRecorder())
            try {
                model.review(MutationAction.TRASH, (1..count).map { tile(it.toLong()) })
                assertEquals(1, coordinator.accepts)
                assertFalse(model.state.value is MediaMutationState.Review)
            } finally { model.dismiss() }
        }
    }

    @Test fun `subset review is shown even when opted out and never offers the opt-out`() = runBlocking {
        val coordinator = ReviewCoordinator(rejectSecond = true)
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(confirmTrash = false), PinsRecorder())
        try {
            model.review(MutationAction.TRASH, listOf(tile(1), tile(2)))
            val review = model.state.value as MediaMutationState.Review
            assertEquals(1, review.review.rejected.size)
            assertFalse(review.offersOptOut)
            model.setDontAskAgain(true)
            assertFalse((model.state.value as MediaMutationState.Review).dontAskAgain)
            assertEquals(0, coordinator.accepts)
        } finally { model.dismiss() }
    }

    @Test fun `subset review with the opt-out still on never offers the checkbox`() = runBlocking {
        val coordinator = ReviewCoordinator(rejectSecond = true)
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder())
        try {
            model.review(MutationAction.TRASH, listOf(tile(1), tile(2)))
            assertFalse((model.state.value as MediaMutationState.Review).offersOptOut)
        } finally { model.dismiss() }
    }

    @Test fun `one item Restore asks without an opt-out, and Delete forever still asks when Trash is opted out`() = runBlocking {
        for (action in listOf(MutationAction.RESTORE, MutationAction.PERMANENT_DELETE)) {
            val coordinator = ReviewCoordinator()
            val store = ConfirmStore(confirmTrash = false)
            val model = MediaMutationViewModel(coordinator, SavedStateHandle(), store, PinsRecorder())
            try {
                model.review(action, listOf(tile(1)))
                val review = model.state.value as MediaMutationState.Review
                assertFalse(review.offersOptOut)
                assertEquals(0, coordinator.accepts)
                model.setDontAskAgain(true)
                model.confirm()
                assertEquals(1, coordinator.accepts)
                assertTrue(store.confirmWrites.isEmpty())
            } finally { model.dismiss() }
        }
    }

    private fun tile(id: Long): MediaTile {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
        return MediaTile(key, "$id.jpg", "image/jpeg", 20, 20, 0, 100, 100, 1, 100)
    }

    private class ReviewCoordinator(private val rejectSecond: Boolean = false) : MutationCoordinator {
        var accepts = 0
        override val observationFailure = MutableStateFlow<MutationFailure?>(null)
        override fun retryObservation() = Unit
        override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> {
            val accepted = if (rejectSecond) keys.take(1) else keys
            val rejected = if (rejectSecond) keys.drop(1).map { MutationRejectedItem(it, MutationReason.ITEM_MISSING) } else emptyList()
            val constructor = MutationReview::class.java.declaredConstructors.single { it.parameterCount == 5 }
            constructor.isAccessible = true
            val items = accepted.map { MediaTile(it, "${it}.jpg", "image/jpeg", 20, 20, 0, 100, 100, 1, 100) }
            return (constructor.newInstance(action, items, 1, rejected, emptyList<Any>()) as MutationReview).right()
        }
        override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> {
            accepts++
            return MutationFailure.UNAVAILABLE.left()
        }
        override fun observe(id: OperationId) = emptyFlow<MutationOperation?>()
        override fun pending() = flowOf(emptyList<MutationOperation>())
        override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> = MutationFailure.UNAVAILABLE.left()
        override fun start(scope: CoroutineScope) = Unit
        override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
        override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
        override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun checkAgain(id: OperationId) = Unit
        override suspend fun cancel(id: OperationId) = Unit
        override suspend fun acknowledge(id: OperationId) = Unit
        override suspend fun recover() = Unit
    }
}

internal class ConfirmStore(confirmTrash: Boolean = true, cleanSharedVideos: Boolean = false) : PreferenceStore {
    override val state = MutableStateFlow<PreferenceLoadState>(PreferenceLoadState.Ready(
        AppPreferences(confirmTrash = confirmTrash, cleanSharedVideos = cleanSharedVideos)))
    val confirmWrites = mutableListOf<Boolean>()
    override suspend fun updateConfirmTrash(enabled: Boolean): Either<PreferenceUpdateFailure, Unit> {
        confirmWrites += enabled
        return Unit.right()
    }
    override suspend fun updateShareChoice(choice: com.mudlej.mjgallery.preferences.ShareChoice?): Either<PreferenceUpdateFailure, Unit> {
        state.value = PreferenceLoadState.Ready((state.value as PreferenceLoadState.Ready).preferences.copy(shareChoice = choice))
        return Unit.right()
    }
    override suspend fun updateCleanSharedVideos(enabled: Boolean): Either<PreferenceUpdateFailure, Unit> {
        state.value = PreferenceLoadState.Ready((state.value as PreferenceLoadState.Ready).preferences.copy(cleanSharedVideos = enabled))
        return Unit.right()
    }
    override suspend fun updateToggle(toggle: AppToggle, enabled: Boolean): Either<PreferenceUpdateFailure, Unit> {
        val current = (state.value as PreferenceLoadState.Ready).preferences
        state.value = PreferenceLoadState.Ready(current.copy(toggles = current.toggles + (toggle to enabled)))
        return Unit.right()
    }
    override suspend fun updateChoice(choice: AppChoice, value: Enum<*>): Either<PreferenceUpdateFailure, Unit> {
        val current = (state.value as PreferenceLoadState.Ready).preferences
        state.value = PreferenceLoadState.Ready(current.copy(choices = current.choices + (choice to value.name)))
        return Unit.right()
    }
    override suspend fun updateNavigation(selectedRoot: RootDestination, secondaryRoutes: List<SecondaryRouteDescriptor>) = Unit.right()
    override suspend fun updateLocale(locale: AppLocale) = Unit.right()
    override suspend fun updateTheme(theme: AppTheme) = Unit.right()
    override suspend fun updatePalette(palette: AppPalette) = Unit.right()
    override suspend fun updateTimelineGridColumns(profile: TimelineGridProfile, choice: TimelineGridColumnChoice) = Unit.right()
    override suspend fun updateMediaGridDensity(surface: MediaGridSurface, profile: TimelineGridProfile, density: MediaGridDensity) =
        Unit.right()
    override suspend fun updateAlbumsLayout(layout: CollectionLayout) = Unit.right()
    override suspend fun updateFoldersLayout(layout: CollectionLayout) = Unit.right()
    override suspend fun updateSort(surface: MediaSortSurface, field: MediaSortField, direction: TimelineDirection) = Unit.right()
    override suspend fun updateTrashSort(field: com.mudlej.mjgallery.domain.media.TrashSortField, direction: TimelineDirection) =
        Unit.right()
    override suspend fun updateNavigationAnimations(enabled: Boolean) = Unit.right()
    override suspend fun recordHideTipShown() = Unit.right()
    override suspend fun disableHideTip() = Unit.right()
}
