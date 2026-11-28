package com.mudlej.mjgallery.releasecontrol

import android.Manifest
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

internal class ReleaseMediaAccess : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val couldManage = MediaStore.canManageMedia(context)

    init {
        listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO).forEach {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
        }
        setManageMedia("allow")
    }

    override fun close() = setManageMedia(if (couldManage) "allow" else "default")

    private fun setManageMedia(mode: String) {
        val output = UiDevice.getInstance(instrumentation)
            .executeShellCommand("appops set --uid ${context.packageName} MANAGE_MEDIA $mode")
        check(!output.contains("error", true) && !output.contains("denied", true)) { output }
    }
}
