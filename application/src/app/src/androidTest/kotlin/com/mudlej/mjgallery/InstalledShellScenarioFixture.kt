package com.mudlej.mjgallery

import org.junit.Assert.assertEquals

internal class InstalledShellScenarioFixture private constructor(
    val ui: InstalledUiFixture,
    val deviceState: InstalledDeviceStateFixture,
    val activity: InstalledActivityFixture,
    val shell: InstalledShellFixture,
) : AutoCloseable {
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
