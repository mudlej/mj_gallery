package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.HiddenMediaItem
import com.mudlej.mjgallery.library.TimelineReaderFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditRecoveryViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val coordinator = FakeCoordinator()
    private val hidden = FakeHidden()
    private val models = Models()
    private val first = interrupted("op-1", 7)
    private val second = interrupted("op-2", 8)

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun interrupted(id: String, item: Long) = EditCommit(operation(id), EditCommitMode.REPLACE,
        EditCommitPhase.NEEDS_RESTORE, tile(item).key, "IMG_$item.jpg", originalKept = false)

    private fun model(): EditRecoveryViewModel {
        coordinator.interruptedEntries.value = listOf(first, second)
        return models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(SavedStateHandle(), coordinator, hidden) }.also { idle() }
    }

    @Test fun `restore asks Android for the item, launches once and reports the result`() {
        val model = model()
        assertEquals(first, model.state.value.entry)
        model.restore()
        idle()
        assertEquals(listOf(first.source), coordinator.consents)
        assertSame(SENDER, model.takeConsent())
        assertNull(model.takeConsent())
        model.consentResult(true)
        idle()
        assertEquals(listOf(first.id), coordinator.restores)
        assertEquals(RecoveryMessage.RESTORED, model.state.value.message)
        assertNull(model.state.value.retry)
        model.messageShown()
        idle()
        assertEquals(second, model.state.value.entry)
    }

    @Test fun `a denied consent closes the offer without looping until an explicit retry`() {
        val model = model()
        model.restore(); idle(); model.takeConsent()
        model.consentResult(false)
        idle()
        assertEquals(RecoveryMessage.DENIED, model.state.value.message)
        assertEquals(second, model.state.value.entry)
        assertTrue(coordinator.restores.isEmpty())
        model.retry()
        idle()
        assertEquals(first, model.state.value.entry)
        assertEquals(RecoveryPhase.Asking, model.state.value.phase)
        assertEquals(1, coordinator.consents.size)
    }

    @Test fun `later hides an entry for this run only`() {
        val model = model()
        model.later()
        idle()
        assertEquals(second, model.state.value.entry)
        model.later()
        idle()
        assertNull(model.state.value.entry)
        assertTrue(coordinator.consents.isEmpty() && coordinator.acknowledged.isEmpty())
        val fresh = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(SavedStateHandle(), coordinator, hidden) }
        idle()
        assertEquals(first, fresh.state.value.entry)
    }

    @Test fun `a source that cannot be reached right now is not gone and cannot be discarded`() {
        coordinator.restoreResult = EditCommitFailure.SOURCE_UNAVAILABLE.left()
        val model = model()
        model.restore(); idle(); model.takeConsent(); model.consentResult(true); idle()
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        assertFalse(model.state.value.gone)
        model.discardBackup()
        idle()
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        assertTrue(coordinator.acknowledged.isEmpty())
        coordinator.restoreResult = Unit.right()
        model.restore()
        idle()
        assertEquals(listOf(first.id, first.id), coordinator.restores)
        assertEquals(1, coordinator.consents.size)
        assertEquals(RecoveryMessage.RESTORED, model.state.value.message)
        assertEquals(second, model.state.value.entry)
    }

    @Test fun `a consent that cannot be requested keeps the backup and can be tried again`() {
        coordinator.consent = EditCommitFailure.SOURCE_UNAVAILABLE.left()
        val model = model()
        model.restore()
        idle()
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        assertFalse(model.state.value.gone)
        model.discardBackup()
        idle()
        assertTrue(coordinator.acknowledged.isEmpty())
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        coordinator.consent = SENDER.right()
        model.restore()
        idle()
        assertEquals(listOf(first.source, first.source), coordinator.consents)
        assertSame(SENDER, model.takeConsent())
        model.consentResult(true)
        idle()
        assertEquals(listOf(first.id), coordinator.restores)
    }

    @Test fun `a consent that fails for another reason reports failure with retry`() {
        coordinator.consent = EditCommitFailure.PROVIDER_FAILED.left()
        val model = model()
        model.restore()
        idle()
        assertEquals(RecoveryMessage.FAILED, model.state.value.message)
        assertEquals(first.id, model.state.value.retry)
    }

    @Test fun `a second Restore while one is running is refused`() {
        val model = model()
        model.restore()
        model.restore()
        idle()
        assertEquals(listOf(first.source), coordinator.consents)
    }

    @Test fun `a consent result after the process was recreated is accepted once`() {
        val saved = SavedStateHandle()
        coordinator.interruptedEntries.value = listOf(first, second)
        val before = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(saved, coordinator, hidden) }
        idle()
        before.restore(); idle()
        assertSame(SENDER, before.takeConsent())
        val after = models.create(EditRecoveryViewModel::class.java) {
            EditRecoveryViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }), coordinator, hidden)
        }
        idle()
        assertEquals(RecoveryPhase.ConsentPending, after.state.value.phase)
        after.restore()
        idle()
        assertEquals(1, coordinator.consents.size)
        after.consentResult(true)
        after.consentResult(true)
        idle()
        assertEquals(listOf(first.id), coordinator.restores)
        assertEquals(RecoveryMessage.RESTORED, after.state.value.message)
    }

    @Test fun `an item that no longer exists saves its original as a new item without asking Android`() {
        val gone = first.copy(failure = EditCommitFailure.SOURCE_UNAVAILABLE)
        coordinator.interruptedEntries.value = listOf(gone, second)
        coordinator.progress(gone.id).value = gone.copy(phase = EditCommitPhase.FAILED, failure = EditCommitFailure.INTERRUPTED,
            result = tile(42).key)
        val model = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(SavedStateHandle(), coordinator, hidden) }
        idle()
        assertTrue(model.state.value.gone)
        model.restore()
        model.restore()
        idle()
        assertTrue(coordinator.consents.isEmpty())
        assertEquals(listOf(gone.id), coordinator.restores)
        assertEquals(RecoveryMessage.SAVED_AS_NEW, model.state.value.message)
        assertNull(model.state.value.retry)
        assertEquals(second, model.state.value.entry)
    }

    @Test fun `a gone item the coordinator settles in place is reported as restored`() {
        val gone = first.copy(failure = EditCommitFailure.SOURCE_UNAVAILABLE)
        coordinator.interruptedEntries.value = listOf(gone, second)
        coordinator.progress(gone.id).value = gone.copy(phase = EditCommitPhase.DONE, result = gone.source)
        val model = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(SavedStateHandle(), coordinator, hidden) }
        idle()
        assertTrue(model.state.value.gone)
        model.restore()
        idle()
        assertTrue(coordinator.consents.isEmpty())
        assertEquals(listOf(gone.id), coordinator.restores)
        assertEquals(RecoveryMessage.RESTORED, model.state.value.message)
        assertEquals(second, model.state.value.entry)
    }

    @Test fun `discarding the only kept original is confirmed once more and can be called off`() {
        val gone = first.copy(failure = EditCommitFailure.SOURCE_UNAVAILABLE)
        coordinator.interruptedEntries.value = listOf(gone, second)
        val model = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(SavedStateHandle(), coordinator, hidden) }
        idle()
        model.discardBackup()
        idle()
        assertEquals(RecoveryPhase.ConfirmingDiscard, model.state.value.phase)
        model.keepBackup()
        idle()
        assertEquals(RecoveryPhase.Asking, model.state.value.phase)
        assertTrue(coordinator.acknowledged.isEmpty())
        model.discardBackup(); idle()
        model.confirmDiscard(); idle()
        assertEquals(listOf(gone.id, gone.id), coordinator.acknowledged)
        assertTrue(coordinator.restores.isEmpty())
        assertEquals(second, model.state.value.entry)
        model.discardBackup()
        idle()
        assertEquals(RecoveryPhase.Asking, model.state.value.phase)
    }

    @Test fun `a restore the coordinator saved as a new item says so`() {
        val model = model()
        coordinator.progress(first.id).value = first.copy(phase = EditCommitPhase.DONE, result = tile(42).key)
        model.restore(); idle(); model.takeConsent(); model.consentResult(true); idle()
        assertEquals(RecoveryMessage.SAVED_AS_NEW, model.state.value.message)
    }

    @Test fun `a hidden source hides its file name in the recovery dialog`() {
        hidden.content.value = HiddenContent(emptyList(), listOf(HiddenMediaItem(tile(7), null))).right()
        val model = model()
        assertTrue(model.state.value.sourceHidden)
        hidden.content.value = HiddenContent(emptyList(), emptyList()).right()
        idle()
        assertFalse(model.state.value.sourceHidden)
        hidden.content.value = TimelineReaderFailure.DATABASE_BUSY.left()
        idle()
        assertTrue(model.state.value.sourceHidden)
    }

    private class FakeHidden : HiddenMedia {
        val content = MutableStateFlow<Either<TimelineReaderFailure, HiddenContent>>(
            HiddenContent(emptyList(), emptyList()).right())

        override suspend fun hide(keys: Collection<MediaKey>) = 0
        override suspend fun unhide(keys: Collection<MediaKey>) = 0
        override suspend fun hideAlbum(album: AlbumId) = 0
        override suspend fun unhideAlbum(album: AlbumId) = 0
        override suspend fun prune() = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = content
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> =
            flowOf(HiddenAlbumContent(emptyList()).right())
    }
}
