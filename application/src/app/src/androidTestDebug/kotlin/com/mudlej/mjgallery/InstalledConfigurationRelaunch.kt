package com.mudlej.mjgallery

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicReference

internal fun InstalledActivityFixture.currentActivity(): MainActivity =
    AtomicReference<MainActivity>().also { current -> onActivity(current::set) }.get()

internal fun InstalledActivityFixture.awaitRelaunchFrom(previous: MainActivity) {
    val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
    do {
        awaitResumed()
        if (currentActivity() !== previous) return
        SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("The configuration change did not relaunch MainActivity")
}

internal fun InstalledActivityFixture.relaunchThroughConfigurationChange(ui: InstalledUiFixture) {
    val original = ui.setting("system", "font_scale")
    val scale = original.toFloatOrNull() ?: 1f
    val before = currentActivity()
    ui.putSetting("system", "font_scale", (scale + 0.05f).toString())
    awaitRelaunchFrom(before)
    val nudged = currentActivity()
    ui.putSetting("system", "font_scale", if (original.toFloatOrNull() == null) "1.0" else original)
    awaitRelaunchFrom(nudged)
}
