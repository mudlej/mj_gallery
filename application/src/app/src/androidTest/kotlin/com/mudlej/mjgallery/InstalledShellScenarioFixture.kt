package com.mudlej.mjgallery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue

internal class InstalledShellScenarioFixture private constructor(
    val ui: InstalledUiFixture,
    val deviceState: InstalledDeviceStateFixture,
    val activity: InstalledActivityFixture,
    val shell: InstalledShellFixture,
) : AutoCloseable {
    fun assumeNoInheritedMediaAccess() {
        val context = ui.instrumentation.targetContext
        val granted = buildList {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT >= 33) addAll(listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO))
            if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }.filter { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        assumeTrue("Needs the first-run no-media-access state, but an earlier test in this instrumentation process " +
            "granted $granted and revoking would kill it; run this class alone", granted.isEmpty())
    }

    override fun close() {
        closeInstalledFixtures(
            "app-owned preferences and Activity" to activity,
            "external device configuration" to deviceState,
            "UiAutomator automation flags" to ui,
        )
    }

    companion object {
        fun launch(): InstalledShellScenarioFixture {
            val ui = InstalledUiFixture()
            var deviceState: InstalledDeviceStateFixture? = null
            var activity: InstalledActivityFixture? = null
            try {
                assertEquals(DEBUG_PACKAGE, ui.instrumentation.targetContext.packageName)
                deviceState = InstalledDeviceStateFixture(ui)
                activity = InstalledActivityFixture(ui, restorePreferences = true)
                activity.launch()
                val shell = InstalledShellFixture(ui, activity)
                shell.returnToRoot()
                shell.normalizeEnglish()
                return InstalledShellScenarioFixture(ui, deviceState, activity, shell)
            } catch (failure: Throwable) {
                listOfNotNull(
                    activity?.let { "Activity" to it },
                    deviceState?.let { "device state" to it },
                    "UiAutomator flags" to ui,
                ).forEach { (label, fixture) ->
                    runCatching { fixture.close() }.onFailure(failure::addSuppressed)
                }
                throw failure
            }
        }
    }
}
