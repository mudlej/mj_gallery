package com.mudlej.mjgallery.integration

import android.os.Bundle
import android.os.Parcel
import android.view.View
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerReturnSavedStateTest {
    @Test fun deliveredResultSurvivesRecreationAndParcelRestoreBeforeReceiptWithGateStillClosed() = restoresAcrossProcess(RESULT)

    @Test fun aSearchResultSurvivesRecreationAndParcelRestoreWithItsQuery() =
        restoresAcrossProcess(RESULT.copy(collection = MediaCollection(MediaCollectionMembership.Search("رحلة Été"))))

    private fun restoresAcrossProcess(result: MediaViewingRequest) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val first = Owner()
            val model = first.model()
            model.delivered(result)
            val request = requireNotNull(model.state.value?.pending)
            val oldView = View(instrumentation.targetContext)
            val oldGate = ViewerReturnDrawGate(oldView)
            oldGate.block()
            assertTrue("Blocked draw must be cancelled", oldView.viewTreeObserver.dispatchOnPreDraw())
            val snapshot = first.save()
            val parcel = Parcel.obtain()
            val restoredBundle = try {
                parcel.writeBundle(snapshot)
                parcel.setDataPosition(0)
                requireNotNull(parcel.readBundle(javaClass.classLoader))
            } finally { parcel.recycle() }
            val recreated = Owner(snapshot, first.viewModelStore)
            assertSame(model, recreated.model())
            oldGate.release()
            first.viewModelStore.clear()
            val restoredOwner = Owner(restoredBundle)
            val restored = restoredOwner.model()
            assertNotSame(model, restored)
            assertEquals(request, restored.state.value?.pending)
            assertEquals(result.collection, restored.state.value?.pending?.collection)
            val view = View(instrumentation.targetContext)
            val gate = ViewerReturnDrawGate(view)
            if (restored.state.value?.pending != null) gate.block()
            assertTrue(view.viewTreeObserver.dispatchOnPreDraw())
            val stale = ViewerReturnReceipt("stale", ViewerReturnOutcome.PLACED)
            if (restored.acknowledge(stale)) gate.release()
            assertTrue("Stale receipt cannot reveal the browser", view.viewTreeObserver.dispatchOnPreDraw())
            val placed = ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED)
            assertTrue(restored.acknowledge(placed))
            gate.release()
            assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
            assertFalse(restored.acknowledge(placed))
            val completed = Owner(restoredOwner.save())
            assertNull(completed.model().state.value?.pending)
            restoredOwner.viewModelStore.clear()
            completed.viewModelStore.clear()
        }
    }

    private class Owner(saved: Bundle? = null, override val viewModelStore: ViewModelStore = ViewModelStore()) :
        SavedStateRegistryOwner, ViewModelStoreOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
        init {
            controller.performAttach()
            enableSavedStateHandles()
            controller.performRestore(saved)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
        fun model(): ViewerReturnViewModel {
            val extras = MutableCreationExtras().apply {
                this[SAVED_STATE_REGISTRY_OWNER_KEY] = this@Owner
                this[VIEW_MODEL_STORE_OWNER_KEY] = this@Owner
            }
            return ViewModelProvider.create(this, viewModelFactory {
                initializer { ViewerReturnViewModel(createSavedStateHandle()) }
            }, extras)[ViewerReturnViewModel::class]
        }
        fun save() = Bundle().also(controller::performSave)
    }

    private companion object {
        val RESULT = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline),
            MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()),
                "one.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 100))
    }
}
