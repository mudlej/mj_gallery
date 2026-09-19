package com.mudlej.mjgallery.media

import android.content.ComponentCallbacks2
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

@Suppress("DEPRECATION")
class PreviewTrimMemoryTest {
    private val requests = PreviewWorkCoordinator(
        PreviewWorkEngine { _, _ -> error("Trimming must never enqueue work") },
        PreviewPerformanceCounters(),
    )
    private val controller = CoilPreviewCacheController(requests)

    @Test fun `unknown levels below the first pressure band do not cancel prefetch`() {
        val receipt = requests.prefetchReceipt()
        for (level in listOf(-1, 0, ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE - 1)) {
            controller.onTrimMemory(level)
            assertEquals(receipt, requests.prefetchReceipt())
        }
    }

    @Test fun `all pressure and visibility bands invalidate speculative receipts including intermediate levels`() {
        for (level in listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW - 1,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN - 1,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND - 1,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE + 1,
        )) {
            repeat(2) {
                val receipt = requests.prefetchReceipt()
                controller.onTrimMemory(level)
                assertNotEquals(receipt, requests.prefetchReceipt(), "level=$level")
            }
        }
    }
}
