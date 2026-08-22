package com.mudlej.mjgallery.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileProducer {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun produceStageZeroStartupProfile() {
        baselineProfileRule.collect(
            packageName = TARGET_PACKAGE,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            val settings = device.wait(Until.findObject(By.text("Settings")), TIMEOUT_MILLIS / 2)
                ?: device.wait(Until.findObject(By.text("الإعدادات")), TIMEOUT_MILLIS / 2)
            assertTrue("The profiled shell did not become interactive", settings != null)
            settings!!.click()
            assertTrue(
                "The configuration route did not open",
                device.wait(Until.hasObject(By.text("Language")), TIMEOUT_MILLIS / 2) ||
                    device.wait(Until.hasObject(By.text("اللغة")), TIMEOUT_MILLIS / 2),
            )
        }
    }

    private companion object {
        const val TARGET_PACKAGE = "com.mudlej.mjgallery.benchmark"
        const val TIMEOUT_MILLIS = 10_000L
    }
}
