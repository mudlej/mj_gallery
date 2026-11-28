package com.mudlej.mjgallery.integration

import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mudlej.mjgallery.ViewerActivity
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.feature.viewer.toViewerBundle
import com.mudlej.mjgallery.feature.viewer.ViewerOpeningViewModel
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import arrow.core.Either
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerReturnNavigationTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun activityResultRecreationAndPresentedPageKeepRealWindowBlockedUntilPhysicalReceipt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val navigation = AtomicReference<ViewerNavigation>()
        val currentActivity = AtomicReference<ComponentActivity>()
        val ready = CountDownLatch(1)
        val restored = CountDownLatch(1)
        val readStarted = CountDownLatch(1)
        val presented = CountDownLatch(1)
        val placed = CountDownLatch(1)
        val read = CompletableDeferred<Unit>()
        var allowPlacement by mutableStateOf(false)
        val registry = object : ActivityResultRegistry() {
            var requestCode: Int? = null
            override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                requestCode = code
            }
        }
        val registryOwner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val factory = viewModelFactory { initializer { ViewerOpeningViewModel(Previews()) } }
        fun install(activity: ComponentActivity, recreated: Boolean) {
            currentActivity.set(activity)
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    val nav = rememberViewerNavigation(activity, factory)
                    val request = nav.returned.value
                    var page by remember { mutableStateOf<ViewerReturnRequest?>(null) }
                    SideEffect {
                        navigation.set(nav)
                        ready.countDown()
                        if (recreated && request != null) restored.countDown()
                    }
                    LaunchedEffect(request) {
                        if (request != null) {
                            readStarted.countDown()
                            read.await()
                            page = request
                        }
                    }
                    Box(Modifier.fillMaxSize().then(nav.returnPlacement)) {
                        if (page != null) {
                            SideEffect { presented.countDown() }
                            if (allowPlacement) Box(Modifier.fillMaxSize().onPlaced {
                                if (it.size.width > 0 && it.size.height > 0) {
                                    nav.returnPlaced(ViewerReturnReceipt(checkNotNull(page).id, ViewerReturnOutcome.PLACED))
                                    placed.countDown()
                                }
                            })
                        }
                    }
                }
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { install(it, false) }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            scenario.onActivity { navigation.get().open(RESULT) }
            assertNotNull(registry.requestCode)
            scenario.onActivity {
                registry.dispatchResult(checkNotNull(registry.requestCode), Activity.RESULT_OK,
                    Intent().putExtra(ViewerActivity.EXTRA_REQUEST, RESULT.toViewerBundle()))
                assertTrue("Result delivery closes the real gate synchronously", it.window.decorView.viewTreeObserver.dispatchOnPreDraw())
            }
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            val id = navigation.get().returned.value!!.id
            val listener = ActivityLifecycleCallback { activity, stage ->
                if (activity is ComponentActivity && stage == Stage.CREATED) install(activity, true)
            }
            instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(listener) }
            try {
                instrumentation.runOnMainSync { currentActivity.get().recreate() }
                assertTrue(restored.await(5, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    assertEquals(id, navigation.get().returned.value?.id)
                    assertTrue("Recreated composition restores the gate", currentActivity.get().window.decorView.viewTreeObserver.dispatchOnPreDraw())
                }
                read.complete(Unit)
                assertTrue(presented.await(5, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    navigation.get().returnPlaced(ViewerReturnReceipt("stale", ViewerReturnOutcome.PLACED))
                    assertTrue("Presented page and stale receipt cannot release the gate", currentActivity.get().window.decorView.viewTreeObserver.dispatchOnPreDraw())
                    allowPlacement = true
                }
                assertTrue(placed.await(5, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    assertFalse("Physical matching placement releases the gate", currentActivity.get().window.decorView.viewTreeObserver.dispatchOnPreDraw())
                }
            } finally {
                read.complete(Unit)
                instrumentation.runOnMainSync {
                    navigation.get().returned.value?.let {
                        navigation.get().returnPlaced(ViewerReturnReceipt(it.id, ViewerReturnOutcome.CANCELLED))
                    }
                    ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(listener)
                }
            }
        }
    }

    private class Previews : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> = error("Video return must not decode")
        override fun offerOpening(frame: ViewerFrame): String = error("No frame prepared")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }

    private companion object {
        val RESULT = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline),
            MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.VIDEO, 7).getOrNull()),
                "one.mp4", "video/mp4", 100, 100, 1000, 1000, 1, 1, 100))
    }
}
