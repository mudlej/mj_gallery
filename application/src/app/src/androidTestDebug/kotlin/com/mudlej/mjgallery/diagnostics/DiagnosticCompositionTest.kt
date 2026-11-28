package com.mudlej.mjgallery.diagnostics

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.MjGalleryApplication
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticCompositionTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test
    fun activityRecreationKeepsTheSameEagerApplicationRecorderCapability() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
            as MjGalleryApplication
        val eagerCapability = application.diagnostics
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
            scenario.onActivity { assertSame(eagerCapability, application.diagnostics) }
        }
    }
}
