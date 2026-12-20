package com.mudlej.mjgallery.benchmark

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.util.regex.Pattern

internal class LocalizedText(
    val english: String,
    val arabic: String,
) {
    private val pattern = Pattern.compile("^(?:${Pattern.quote(english)}|${Pattern.quote(arabic)})$")
    val selector = By.text(pattern)
    val descriptionSelector = By.desc(pattern)

    fun find(device: UiDevice, timeoutMillis: Long): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (true) {
            val node = device.findObject(descriptionSelector) ?: device.findObject(selector)
            if (node != null) return node
            if (SystemClock.uptimeMillis() >= deadline) return null
            SystemClock.sleep(FIND_POLL_MILLIS)
        }
    }

    private companion object {
        const val FIND_POLL_MILLIS = 100L
    }
}

internal object MediaManagementAccess {
    fun allow(packageName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val output = UiDevice.getInstance(instrumentation)
            .executeShellCommand("appops set --uid $packageName MANAGE_MEDIA allow")
        check(!output.contains("error", ignoreCase = true) && !output.contains("denied", ignoreCase = true)) {
            output
        }
    }
}
