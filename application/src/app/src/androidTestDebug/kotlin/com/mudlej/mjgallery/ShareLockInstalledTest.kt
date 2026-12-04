package com.mudlej.mjgallery

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.library.ShareLockStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareLockInstalledTest {
    @get:Rule val mediaManagement = MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val item = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 987_654_321L).getOrNull()!!,
        "locked.jpg", "image/jpeg", 10, 10, 0, 1, 1, 1, 1)
    private lateinit var store: ShareLockStore

    @Before fun findStore() {
        for (membership in listOf(MediaCollectionMembership.Timeline, MediaCollectionMembership.Locked)) {
            viewer(membership).use { scenario ->
                if (scenario.state != Lifecycle.State.DESTROYED) scenario.onActivity { store = it.shareLock }
            }
            if (::store.isInitialized) break
        }
        runBlocking { store.unlock() }
    }

    @After fun unlock() {
        if (::store.isInitialized) runBlocking { store.unlock() }
        resumed().forEach { activity -> instrumentation.runOnMainSync { activity.finish() } }
    }

    @Test fun whileLockedEveryWayIntoTheAppLandsOnTheLockedPage() {
        runBlocking { store.lock(ShareLock.Items(listOf(item.key))) }
        val context = instrumentation.targetContext
        val entries = listOf(
            Intent(context, MainActivity::class.java),
            Intent(context, PickImageActivity::class.java),
            Intent(context, EditorActivity::class.java),
            Intent(context, MemoryStoryActivity::class.java),
            Intent(Intent.ACTION_VIEW).setClass(context, OpenIntentActivity::class.java)
                .setDataAndType(android.net.Uri.parse("content://media/external/images/media/1"), "image/jpeg"),
            Intent(Intent.ACTION_EDIT).setClass(context, EditIntentActivity::class.java)
                .setDataAndType(android.net.Uri.parse("content://media/external/images/media/1"), "image/jpeg"),
        )
        for (entry in entries) {
            context.startActivity(entry.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue("${entry.component} must end on the locked page", await { resumed().singleOrNull() is LockedActivity })
        }
    }

    @Test fun aLockedViewerShowsOnlyLockedItemsAndClosesOnUnlock() {
        runBlocking { store.lock(ShareLock.Items(listOf(item.key))) }
        viewer(MediaCollectionMembership.Timeline).use { assertEquals(Lifecycle.State.DESTROYED, it.state) }
        viewer(MediaCollectionMembership.Locked).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            runBlocking { store.unlock() }
            assertTrue("The viewer must close once the lock ends", await { scenario.state == Lifecycle.State.DESTROYED })
        }
        viewer(MediaCollectionMembership.Locked).use { assertEquals(Lifecycle.State.DESTROYED, it.state) }
    }

    @Test fun lockingClosesAnOpenViewerAndUnlockingLeavesTheLockedPage() {
        viewer(MediaCollectionMembership.Timeline).use { scenario ->
            runBlocking { store.lock(ShareLock.Items(listOf(item.key))) }
            assertTrue("An open viewer must close once the app locks", await { scenario.state == Lifecycle.State.DESTROYED })
        }
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(await { resumed().singleOrNull() is LockedActivity })
        runBlocking { store.unlock() }
        assertTrue("Unlocking must return to the gallery", await { resumed().singleOrNull() is MainActivity })
    }

    private fun viewer(membership: MediaCollectionMembership): ActivityScenario<ViewerActivity> =
        ActivityScenario.launch(ViewerActivity.intent(instrumentation.targetContext,
            MediaViewingRequest(MediaCollection(membership), item)))

    private fun resumed(): Collection<Activity> {
        var activities: Collection<Activity> = emptyList()
        instrumentation.runOnMainSync {
            activities = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
        }
        return activities
    }

    private fun await(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }
}
