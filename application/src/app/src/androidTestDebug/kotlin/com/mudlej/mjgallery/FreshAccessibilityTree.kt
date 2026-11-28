package com.mudlej.mjgallery

import android.app.UiAutomation
import android.os.Build
import android.os.SystemClock

internal fun UiAutomation.dropCachedTree() {
    if (Build.VERSION.SDK_INT >= 34) clearCache() else serviceInfo = serviceInfo
}

internal fun UiAutomation.awaitFreshTree(timeoutMillis: Long, condition: () -> Boolean): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMillis
    while (true) {
        dropCachedTree()
        if (condition()) return true
        if (SystemClock.uptimeMillis() >= deadline) return false
        SystemClock.sleep(16)
    }
}
