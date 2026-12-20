package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditExportServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keepAlive: EditKeepAlive = AndroidEditKeepAlive(context)

    @Suppress("DEPRECATION")
    private fun serviceRunning(): Boolean = context.getSystemService(ActivityManager::class.java).getRunningServices(50)
        .any { it.service.className == EditExportService::class.java.name && it.foreground }

    private suspend fun awaitRunning(running: Boolean) = withTimeout(10_000) { while (serviceRunning() != running) delay(50) }

    private fun exportNotification(): Notification? = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.notification.channelId == "media_edit_export" }?.notification

    private suspend fun awaitActions(expected: Int) {
        if (!context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return
        var found: Notification? = null
        withTimeout(10_000) {
            while (found == null) {
                found = exportNotification()
                if (found == null) delay(50)
            }
        }
        val notification = checkNotNull(found) { "export notification missing" }
        assertEquals("export notification actions", expected, notification.actions?.size ?: 0)
    }

    @After fun idle() = runBlocking {
        assertTrue(EditExports.activity.value.idle)
        awaitRunning(false)
    }

    @Test fun cancelActionCancelsTheRunningExportAndTheServiceStops() = runBlocking {
        val job = Job()
        val progress = MutableStateFlow<Int?>(null)
        val running = EditExports.begin(context, job, progress)
        try {
            awaitRunning(true)
            progress.value = 40
            context.startService(Intent(context, EditExportService::class.java).setAction(EditExportService.ACTION_CANCEL))
            withTimeout(10_000) { job.join() }
            assertTrue(job.isCancelled)
        } finally {
            EditExports.end(running)
        }
    }

    @Test fun anEndedExportStopsTheService() = runBlocking {
        val job = Job()
        val running = EditExports.begin(context, job, MutableStateFlow(null))
        awaitRunning(true)
        awaitActions(1)
        EditExports.end(running)
        awaitRunning(false)
        assertFalse(job.isCancelled)
        job.cancel()
    }

    @Test fun aKeepAliveHoldsTheServiceAndClosingTwiceIsHarmless() = runBlocking {
        val hold = keepAlive.acquire()
        awaitRunning(true)
        awaitActions(0)
        assertEquals(1, EditExports.activity.value.holds)
        hold.close()
        hold.close()
        assertEquals(0, EditExports.activity.value.holds)
        awaitRunning(false)
    }

    @Test fun theServiceStopsOnlyWhenTheExportAndEveryHoldHaveEnded() = runBlocking {
        val first = keepAlive.acquire()
        val job = Job()
        val running = EditExports.begin(context, job, MutableStateFlow(10))
        awaitRunning(true)
        first.close()
        delay(1_000)
        assertTrue(serviceRunning())
        val second = keepAlive.acquire()
        EditExports.end(running)
        delay(1_000)
        assertTrue(serviceRunning())
        assertFalse(job.isCancelled)
        second.close()
        awaitRunning(false)
        job.cancel()
    }
}
