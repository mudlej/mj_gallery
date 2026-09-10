package com.mudlej.mjgallery

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.preferences.AppLocale
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledPlatformLocaleControlTest {
    private lateinit var fixture: InstalledShellScenarioFixture

    @Before
    fun launchInstalledShell() {
        fixture = InstalledShellScenarioFixture.launch()
    }

    @After
    fun restoreInstalledShell() {
        if (::fixture.isInitialized) fixture.close()
    }

    @Test
    fun api33PlatformAppLanguagesRecreateUiAndPersistAuthority() {
        assertTrue("The installed App Languages control requires API 33+ and must never be skipped",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val controls = listOf(
            PlatformLocaleControl("en", AppLocale.ENGLISH, ROOTS, "Main destinations"),
            PlatformLocaleControl("ar", AppLocale.ARABIC, ARABIC_ROOTS, "الوجهات الرئيسية"),
            PlatformLocaleControl("", AppLocale.SYSTEM, null, null),
        )
        controls.forEach { control ->
            fixture.shell.returnToRoot()
            fixture.deviceState.setExternalAppLocales(control.tags)
            assertEquals("Platform rejected externally requested App Languages '${control.tags}'",
                fixture.deviceState.normalizedLocaleTags(control.tags),
                fixture.deviceState.normalizedLocaleTags(fixture.deviceState.externalAppLocales()))
            fixture.activity.awaitResumed()
            fixture.activity.recreate()
            fixture.activity.awaitResumed()
            val expectedRoots: List<String>
            val expectedNavigation: String
            if (control.roots != null && control.navigationDescription != null) {
                expectedRoots = control.roots
                expectedNavigation = control.navigationDescription
            } else {
                val language = AtomicReference<String>()
                fixture.activity.onActivity { language.set(it.resources.configuration.locales[0].language) }
                val arabicSystem = language.get() == "ar"
                expectedRoots = if (arabicSystem) ARABIC_ROOTS else ROOTS
                expectedNavigation = if (arabicSystem) "الوجهات الرئيسية" else "Main destinations"
            }
            fixture.ui.waitForRootNavigation(expectedNavigation)
            expectedRoots.forEach(fixture.ui::waitForText)
            fixture.shell.assertPersistedLocale(control.locale)
        }
    }
}
