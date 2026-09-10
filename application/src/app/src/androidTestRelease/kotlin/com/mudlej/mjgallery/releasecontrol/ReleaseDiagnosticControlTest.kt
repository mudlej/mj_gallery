package com.mudlej.mjgallery.releasecontrol

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.MjGalleryApplication
import com.mudlej.mjgallery.diagnostics.DiagnosticComponent
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticExternalFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticShareRequestFactory
import com.mudlej.mjgallery.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseDiagnosticControlTest {
    @Test
    fun exactMinifiedReleaseSanitizesExportsAndGrantsTheSharesheetTarget() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(PRODUCTION_PACKAGE, context.packageName)
        assertTrue(
            "release target must be non-debuggable",
            context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0,
        )
        val application = context.applicationContext as MjGalleryApplication
        application.diagnostics.clear().fold(
            { failure -> throw AssertionError("could not clear release diagnostics: $failure") },
            {},
        )

        val mediaKey = MediaKey.create(
            ReleaseControlContract.HOSTILE_MEDIA_VOLUME,
            MediaKind.IMAGE,
            Long.MAX_VALUE,
        ).fold(
            { failure -> throw AssertionError("hostile MediaKey was unexpectedly invalid: $failure") },
            { it },
        )
        val diagnosticId = DiagnosticId.create("release_control_hostile_1").fold(
            { failure -> throw AssertionError("release control ID was invalid: $failure") },
            { it },
        )
        application.diagnostics.record(
            DiagnosticEvent.ExternalFailure(
                component = DiagnosticComponent.EXPORT,
                failureCode = DiagnosticExternalFailureCode.MALFORMED_EXTERNAL_DATA,
                severity = DiagnosticSeverity.ERROR,
                diagnosticId = diagnosticId,
                mediaKey = mediaKey,
            ),
        )
        val exportRequest = application.diagnostics.prepareExport()
        val export = application.diagnostics.createExport(exportRequest).fold(
            { failure -> throw AssertionError("production release export failed: $failure") },
            { it },
        )
        assertTrue("release export omitted the hostile allowlisted event", export.eventCount >= 1)
        val share = DiagnosticShareRequestFactory.create(context, export)

        try {
            context.startActivity(
                share.chooserIntent.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            val device = UiDevice.getInstance(instrumentation)
            val shareTarget = requireNotNull(findShareTarget(device)) {
                "ephemerally installed control was absent from the real Sharesheet"
            }
            shareTarget.click()
            val result = requireNotNull(
                device.wait(
                    Until.findObject(By.textStartsWith("STAGE_ZERO_SHARE_GRANT_")),
                    RECEIVER_TIMEOUT_MILLIS,
                ),
            ) { "Sharesheet receiver produced no inspection result" }
            assertEquals(ReleaseControlContract.PASS_TEXT, result.text)
        } finally {
            context.revokeUriPermission(share.contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun findShareTarget(device: UiDevice): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + CHOOSER_TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            device.findObject(By.textContains(ReleaseControlContract.RECEIVER_LABEL))?.let { return it }
            device.findObjects(By.scrollable(true)).forEach { scrollable ->
                runCatching { scrollable.scroll(Direction.DOWN, 0.75f) }
            }
            SystemClock.sleep(250)
        }
        return null
    }

    private companion object {
        const val PRODUCTION_PACKAGE = "com.mudlej.mjgallery"
        const val CHOOSER_TIMEOUT_MILLIS = 20_000L
        const val RECEIVER_TIMEOUT_MILLIS = 20_000L
    }
}
