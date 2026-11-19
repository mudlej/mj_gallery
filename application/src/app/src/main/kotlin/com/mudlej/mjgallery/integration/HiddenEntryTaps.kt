package com.mudlej.mjgallery.integration

internal class HiddenEntryTaps(private val required: Int = 10, private val windowMillis: Long = 1_000L) {
    private var count = 0
    private var last = 0L

    fun tap(trash: Boolean, nowMillis: Long): Boolean {
        if (!trash) {
            count = 0
            return false
        }
        count = if (count > 0 && nowMillis - last <= windowMillis) count + 1 else 1
        last = nowMillis
        if (count < required) return false
        count = 0
        return true
    }
}
