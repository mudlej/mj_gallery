package com.mudlej.mjgallery

import android.Manifest
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.preferences.AppLocale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MediaManagementInstalledTest {
    @Test fun startupRequiresActualGrantAndRechecksCancellationRecreationAndRevocation() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        InstalledUiFixture().use { ui ->
            val deviceState = InstalledDeviceStateFixture(ui)
            val context = ui.instrumentation.targetContext
            val original = MediaStore.canManageMedia(context)
            val readBefore = context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
            try {
                ui.shell("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA ignore")
                InstalledActivityFixture(ui, restorePreferences = true, grantMediaManagement = false).use { activity ->
                    activity.launch()
                    setLocale(activity, AppLocale.ENGLISH)
                    ui.waitForText("Allow media management")
                    assertFalse(ui.device.hasObject(By.desc("Main destinations")))
                    ui.shell("screencap -p /data/local/tmp/mj-management-en.png")
                    ui.waitForText("Open settings").click()
                    assertTrue(ui.device.wait(Until.hasObject(By.pkg("com.android.settings")), 5000))
                    ui.device.pressBack()
                    ui.waitForText("Allow media management")
                    assertFalse(MediaStore.canManageMedia(context))
                    activity.recreate()
                    ui.waitForText("Allow media management")
                    setLocale(activity, AppLocale.ARABIC)
                    ui.waitForText("السماح بإدارة الوسائط")
                    ui.shell("screencap -p /data/local/tmp/mj-management-ar.png")
                    setLocale(activity, AppLocale.ENGLISH)
                    ui.waitForText("Open settings").click()
                    val toggle = requireNotNull(ui.device.wait(Until.findObject(By.checkable(true)), 5000))
                    assertFalse(toggle.isChecked)
                    toggle.click()
                    ui.device.pressBack()
                    ui.waitForRootNavigation()
                    assertTrue(MediaStore.canManageMedia(context))
                    assertEquals("Media management must not enlarge read access", readBefore,
                        context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES))
                    activity.recreate()
                    ui.waitForRootNavigation()
                    ui.shell("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA ignore")
                    assertFalse("The platform grant must actually be revoked", MediaStore.canManageMedia(context))
                    activity.recreate()
                    ui.waitForText("Allow media management")
                    assertFalse(ui.device.hasObject(By.desc("Main destinations")))
                }
            } finally {
                ui.shell("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA ${if (original) "allow" else "default"}")
                deviceState.close()
            }
        }
    }

    private fun setLocale(activity: InstalledActivityFixture, locale: AppLocale) {
        lateinit var adapter: com.mudlej.mjgallery.preferences.AppLocaleAdapter
        activity.onActivity { adapter = it.appLocaleAdapter }
        val store = activity.preferenceStore()
        runBlocking { com.mudlej.mjgallery.preferences.persistAndApplyLocale(locale, store, adapter) }
        activity.awaitResumed()
    }

    @Test fun restoredViewerExposesTheAccessGateInsteadOfBlockingItsFirstDraw() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        InstalledUiFixture().use { ui ->
            val context = ui.instrumentation.targetContext
            val original = MediaStore.canManageMedia(context)
            try {
                ui.shell("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA ignore")
                val key = MediaKey.create("external_primary", MediaKind.IMAGE, Long.MAX_VALUE).getOrNull()!!
                val media = MediaTile(key, "missing.png", "image/png", 80, 80, 0, 1, 1, 1, 1)
                val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), media)
                ActivityScenario.launch<ViewerActivity>(ViewerActivity.intent(context, request)).use {
                    ui.waitForText("Allow media management")
                    assertFalse(ui.device.hasObject(By.res("media-viewer")))
                }
            } finally {
                ui.shell("appops set --uid $DEBUG_PACKAGE MANAGE_MEDIA ${if (original) "allow" else "default"}")
            }
        }
    }
}
