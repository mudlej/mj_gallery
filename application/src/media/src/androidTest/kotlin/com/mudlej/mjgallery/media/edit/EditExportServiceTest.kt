package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditExportServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION")
    private fun serviceRunning(): Boolean = context.getSystemService(ActivityManager::class.java).getRunningServices(50)
        .any { it.service.className == EditExportService::class.java.name && it.foreground }

    @Test fun cancelActionCancelsTheRunningExportAndTheServiceStops() = runBlocking {
        val job = Job()
        val progress = MutableStateFlow<Int?>(null)
        val running = EditExports.begin(context, job, progress)
        try {
            withTimeout(10_000) { while (!serviceRunning()) delay(50) }
            progress.value = 40
            context.startForegroundService(Intent(context, EditExportService::class.java).setAction(EditExportService.ACTION_CANCEL))
            withTimeout(10_000) { job.join() }
            assertTrue(job.isCancelled)
        } finally {
            EditExports.end(running)
        }
        withTimeout(10_000) { while (serviceRunning()) delay(50) }
        assertFalse(serviceRunning())
    }

    @Test fun anEndedExportStopsTheService() = runBlocking {
        val job = Job()
        val running = EditExports.begin(context, job, MutableStateFlow(null))
        withTimeout(10_000) { while (!serviceRunning()) delay(50) }
        EditExports.end(running)
        withTimeout(10_000) { while (serviceRunning()) delay(50) }
        assertFalse(job.isCancelled)
        job.cancel()
    }
}
