package com.mudlej.mjgallery

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.integration.HiddenAccess
import com.mudlej.mjgallery.integration.UnlockPrompt
import com.mudlej.mjgallery.integration.UnlockResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerHiddenLockTest {
    @get:Rule val mediaManagement = MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val item = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 987_654_321L).getOrNull()!!,
        "locked.jpg", "image/jpeg", 10, 10, 0, 1, 1, 1, 1)

    @Test fun aLockedViewerRefusesAHiddenRequest() {
        val access = access()
        instrumentation.runOnMainSync { access.close() }
        launch(MediaCollectionMembership.Hidden()).use { scenario ->
            assertEquals(Lifecycle.State.DESTROYED, scenario.state)
        }
        launch(MediaCollectionMembership.Hidden(com.mudlej.mjgallery.domain.media.AlbumId("external_primary", "Pictures/Trips/")))
            .use { scenario -> assertEquals(Lifecycle.State.DESTROYED, scenario.state) }
    }

    @Test fun anUnlockedHiddenViewerClosesWhenTheUnlockEnds() {
        val access = access()
        instrumentation.runOnMainSync {
            access.close()
            access.requestOpen(task = -1) { UnlockPrompt { done -> done(UnlockResult.SUCCEEDED); {} } }
        }
        assertTrue(access.unlocked.value)
        launch(MediaCollectionMembership.Hidden()).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            instrumentation.runOnMainSync { access.close() }
            assertTrue("The viewer must close once Hidden locks", awaitState(scenario, Lifecycle.State.DESTROYED))
        }
    }

    private fun access(): HiddenAccess {
        lateinit var access: HiddenAccess
        launch(MediaCollectionMembership.Timeline).use { scenario -> scenario.onActivity { access = it.hiddenAccess } }
        return access
    }

    private fun launch(membership: MediaCollectionMembership): ActivityScenario<ViewerActivity> =
        ActivityScenario.launch(ViewerActivity.intent(instrumentation.targetContext,
            MediaViewingRequest(MediaCollection(membership), item)))

    private fun awaitState(scenario: ActivityScenario<ViewerActivity>, state: Lifecycle.State): Boolean {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (scenario.state == state) return true
            SystemClock.sleep(16)
        }
        return scenario.state == state
    }
}
