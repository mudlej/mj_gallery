package com.mudlej.mjgallery.feature.editor

import arrow.core.left
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditRecoveryViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val coordinator = FakeCoordinator()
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
        return models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(coordinator) }.also { idle() }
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
        val fresh = models.create(EditRecoveryViewModel::class.java) { EditRecoveryViewModel(coordinator) }
        idle()
        assertEquals(first, fresh.state.value.entry)
    }

    @Test fun `an unavailable source offers to discard the backup`() {
        coordinator.restoreResult = EditCommitFailure.SOURCE_UNAVAILABLE.left()
        val model = model()
        model.restore(); idle(); model.takeConsent(); model.consentResult(true); idle()
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        model.discardBackup()
        idle()
        assertEquals(listOf(first.id), coordinator.acknowledged)
        assertEquals(second, model.state.value.entry)
    }

    @Test fun `a consent that cannot be requested for a missing item also offers the discard`() {
        coordinator.consent = EditCommitFailure.SOURCE_UNAVAILABLE.left()
        val model = model()
        model.restore()
        idle()
        assertEquals(RecoveryPhase.Unavailable, model.state.value.phase)
        coordinator.consent = EditCommitFailure.PROVIDER_FAILED.left()
        model.later()
        idle()
        model.restore()
        idle()
        assertEquals(RecoveryMessage.FAILED, model.state.value.message)
        assertEquals(second.id, model.state.value.retry)
    }
}
