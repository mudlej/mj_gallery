package com.mudlej.mjgallery

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledMediaPermissionControlTest {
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
    @BackupRestoreDeviceControl
    fun verifyRevokedMediaPermission() {
        fixture.shell.assertPermissionState(MediaPermissionState.REVOKED)
        fixture.shell.assertRevokedRootSurfaces()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyFullMediaPermission() {
        fixture.shell.assertPermissionState(MediaPermissionState.FULL)
        fixture.shell.assertGrantedRootChromeHasNoInventedBody()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifySelectedMediaPermission() {
        assertTrue("Selected-media access exists only on API 34+", Build.VERSION.SDK_INT >= 34)
        fixture.shell.assertPermissionState(MediaPermissionState.SELECTED)
        fixture.shell.assertGrantedRootChromeHasNoInventedBody()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyPostRevokeMediaPermission() {
        fixture.shell.assertPermissionState(MediaPermissionState.REVOKED)
        fixture.shell.assertRevokedRootSurfaces()
    }
}
