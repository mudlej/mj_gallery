package com.mudlej.mjgallery

import android.os.Build
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.rules.ExternalResource

internal class MediaManagementTestGrant : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val previous = if (Build.VERSION.SDK_INT >= 31) MediaStore.canManageMedia(context) else null

    init { if (previous != null) setMode("allow") }

    override fun close() { previous?.let { setMode(if (it) "allow" else "default") } }

    private fun setMode(mode: String) {
        check(context.packageName == DEBUG_PACKAGE)
        val output = UiDevice.getInstance(instrumentation).executeShellCommand("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA $mode")
        check(!output.contains("error", true) && !output.contains("denied", true)) { output }
    }
}

class MediaManagementGrantRule : ExternalResource() {
    private var grant: MediaManagementTestGrant? = null
    override fun before() { grant = MediaManagementTestGrant() }
    override fun after() { grant?.close(); grant = null }
}
