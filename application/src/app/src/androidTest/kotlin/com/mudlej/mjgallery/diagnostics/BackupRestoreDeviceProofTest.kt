package com.mudlej.mjgallery.diagnostics

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticComponent
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExternalFailureCode
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.PreferenceStore
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class BackupRestoreDeviceControl

@RunWith(AndroidJUnit4::class)
@BackupRestoreDeviceControl
class BackupRestoreDeviceProofTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val deviceContext = context.createDeviceProtectedStorageContext()

    @Test
    fun seedExcludedState() = runBlocking {
        val controls = appControls()

        controls.preferences.apply {
            assertRight(updateNavigation(RootDestination.MEMORIES, emptyList()))
            assertRight(updateLocale(AppLocale.ARABIC))
            assertRight(updateTheme(AppTheme.DARK))
            assertRight(updatePalette(AppPalette.FOREST))
            assertRight(
                updateTimelineGridColumns(
                    TimelineGridProfile.COMPACT,
                    TimelineGridColumnChoice.FOUR,
                ),
            )
            assertRight(
                updateTimelineGridColumns(
                    TimelineGridProfile.EXPANDED,
                    TimelineGridColumnChoice.EIGHT,
                ),
            )
        }
        assertEquals(
            PreferenceLoadState.Ready(
                AppPreferences(
                    selectedRoot = RootDestination.MEMORIES,
                    locale = AppLocale.ARABIC,
                    theme = AppTheme.DARK,
                    palette = AppPalette.FOREST,
                    compactTimelineGridColumns = TimelineGridColumnChoice.FOUR,
                    expandedTimelineGridColumns = TimelineGridColumnChoice.EIGHT,
                ),
            ),
            controls.preferences.state.first { it !is PreferenceLoadState.Loading },
        )

        val recorder = controls.diagnostics
        recorder.refresh()
        val proofId = DiagnosticId.create(PROOF_MARKER).fold(
            { throw AssertionError("Backup proof diagnostic id is invalid: $it") },
            { it },
        )
        val mediaKey = MediaKey.create("external", MediaKind.IMAGE, 42).fold(
            { throw AssertionError("Backup proof media key is invalid: $it") },
            { it },
        )
        recorder.record(
            DiagnosticEvent.ExternalFailure(
                component = DiagnosticComponent.FILE_STORAGE,
                failureCode = DiagnosticExternalFailureCode.WRITE_FAILED,
                severity = DiagnosticSeverity.ERROR,
                diagnosticId = proofId,
                mediaKey = mediaKey,
            ),
        )
        recorder.refresh()
        credentialMarkers(context).forEach(::seedMarker)
        deviceMarkers(deviceContext).forEach(::seedMarker)
        seedDatabase(context, CREDENTIAL_DATABASE)
        seedDatabase(deviceContext, DEVICE_DATABASE)
        assertTrue(
            context.getSharedPreferences(CREDENTIAL_PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(MARKER_KEY, PROOF_MARKER).commit(),
        )
        assertTrue(
            deviceContext.getSharedPreferences(DEVICE_PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(MARKER_KEY, PROOF_MARKER).commit(),
        )

        val diagnosticDirectory = File(context.noBackupFilesDir, DIAGNOSTIC_DIRECTORY)
        val metadata = when (val read = DiagnosticMetadataStore(File(diagnosticDirectory, METADATA_FILE)).read()) {
            is MetadataReadResult.Valid -> read.metadata
            else -> throw AssertionError("Diagnostic metadata was not durably seeded: $read")
        }
        val shards = diagnosticDirectory.listFiles()
            ?.filter { it.extension == "ndjson" }
            .orEmpty()
        assertTrue("No diagnostic shard was durably seeded", shards.isNotEmpty())
        assertTrue("Seed diagnostic marker is missing", shards.any { PROOF_MARKER in it.readText() })
        assertTrue(
            "Seed diagnostic did not exercise the token key/epoch",
            shards.any { "\"media_token_epoch\":" in it.readText() && "\"media_token\":" in it.readText() },
        )

        val receipt = File(context.cacheDir, RECEIPT_FILE)
        receipt.writeText(
            buildString {
                appendLine("epoch=${metadata.epochTag}")
                appendLine("keyDigest=${sha256(metadata.hmacKey)}")
                appendLine("shards=${shards.joinToString(",") { it.name }}")
                appendLine("marker=$PROOF_MARKER")
            },
        )
        assertTrue(receipt.isFile)
    }

    @Test
    fun verifyExcludedStateWasNotTransferred() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val seededEpoch = requireArgument(arguments.getString("mjSeededEpoch"), "mjSeededEpoch")
        val seededKeyDigest = requireArgument(arguments.getString("mjSeededKeyDigest"), "mjSeededKeyDigest")
        val seededShards = requireArgument(arguments.getString("mjSeededShards"), "mjSeededShards")
            .split(',')
            .filter(String::isNotEmpty)
        val marker = requireArgument(arguments.getString("mjSeededMarker"), "mjSeededMarker")
        assertEquals(PROOF_MARKER, marker)

        credentialMarkers(context).forEach(::assertMissing)
        deviceMarkers(deviceContext).forEach(::assertMissing)
        assertFalse(context.getDatabasePath(CREDENTIAL_DATABASE).exists())
        assertFalse(deviceContext.getDatabasePath(DEVICE_DATABASE).exists())
        assertFalse(context.getSharedPreferences(CREDENTIAL_PREFERENCES, Context.MODE_PRIVATE).contains(MARKER_KEY))
        assertFalse(deviceContext.getSharedPreferences(DEVICE_PREFERENCES, Context.MODE_PRIVATE).contains(MARKER_KEY))
        assertFalse(File(context.cacheDir, RECEIPT_FILE).exists())

        val controls = appControls()
        val loaded = controls.preferences.state.first { it !is PreferenceLoadState.Loading }
        assertEquals(PreferenceLoadState.Ready(AppPreferences()), loaded)

        val recorder = controls.diagnostics
        recorder.refresh()
        val diagnosticDirectory = File(context.noBackupFilesDir, DIAGNOSTIC_DIRECTORY)
        val currentMetadata = when (val read = DiagnosticMetadataStore(File(diagnosticDirectory, METADATA_FILE)).read()) {
            is MetadataReadResult.Valid -> read.metadata
            else -> throw AssertionError("Fresh diagnostic metadata is unavailable: $read")
        }
        assertNotEquals("Seeded diagnostic token epoch was transferred", seededEpoch, currentMetadata.epochTag)
        assertNotEquals("Seeded diagnostic token key was transferred", seededKeyDigest, sha256(currentMetadata.hmacKey))
        val currentShards = diagnosticDirectory.listFiles()?.filter { it.extension == "ndjson" }.orEmpty()
        assertTrue("A seeded diagnostic shard was transferred", currentShards.none { it.name in seededShards })
        assertTrue("The seeded diagnostic record was transferred", currentShards.none { marker in it.readText() })
    }

    private fun seedMarker(file: File) {
        val parent = requireNotNull(file.parentFile)
        assertTrue(parent.isDirectory || parent.mkdirs())
        file.writeText(PROOF_MARKER)
        assertEquals(PROOF_MARKER, file.readText())
    }

    private fun seedDatabase(storageContext: Context, name: String) {
        storageContext.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { database ->
            database.execSQL("CREATE TABLE backup_proof (marker TEXT NOT NULL)")
            database.execSQL("INSERT INTO backup_proof(marker) VALUES (?)", arrayOf(PROOF_MARKER))
        }
        assertTrue(storageContext.getDatabasePath(name).isFile)
    }

    private fun credentialMarkers(storageContext: Context): List<File> = listOf(
        File(storageContext.dataDir, CREDENTIAL_ROOT_MARKER),
        File(storageContext.filesDir, CREDENTIAL_FILE_MARKER),
        File(
            storageContext.getExternalFilesDir(null)
                ?: throw AssertionError("External app storage is unavailable for backup proof"),
            EXTERNAL_MARKER,
        ),
    )

    private fun deviceMarkers(storageContext: Context): List<File> = listOf(
        File(storageContext.dataDir, DEVICE_ROOT_MARKER),
        File(storageContext.filesDir, DEVICE_FILE_MARKER),
    )

    private fun appControls(): AppControls {
        lateinit var controls: AppControls
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                controls = AppControls(activity.preferenceStore, activity.diagnosticRecorder)
            }
        } finally {
            scenario.close()
        }
        return controls
    }

    private fun assertMissing(file: File) = assertFalse("Restored excluded marker: ${file.absolutePath}", file.exists())

    private fun requireArgument(value: String?, name: String): String =
        value?.takeIf(String::isNotBlank) ?: throw AssertionError("Missing required instrumentation argument $name")

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun <L> assertRight(value: arrow.core.Either<L, Unit>) {
        value.fold(
            { throw AssertionError("App-owned seed API rejected state: $it") },
            { Unit },
        )
    }

    private data class AppControls(
        val preferences: PreferenceStore,
        val diagnostics: LocalDiagnosticRecorder,
    )

    private companion object {
        const val PROOF_MARKER = "BackupRestoreProof_20260817"
        const val MARKER_KEY = "marker"
        const val RECEIPT_FILE = "backup-proof-receipt.txt"
        const val DIAGNOSTIC_DIRECTORY = "diagnostics"
        const val METADATA_FILE = "metadata.bin"
        const val CREDENTIAL_ROOT_MARKER = "stage-zero-root-marker"
        const val CREDENTIAL_FILE_MARKER = "stage-zero-file-marker"
        const val EXTERNAL_MARKER = "stage-zero-external-marker"
        const val DEVICE_ROOT_MARKER = "stage-zero-device-root-marker"
        const val DEVICE_FILE_MARKER = "stage-zero-device-file-marker"
        const val CREDENTIAL_DATABASE = "stage-zero-marker.db"
        const val DEVICE_DATABASE = "stage-zero-device-marker.db"
        const val CREDENTIAL_PREFERENCES = "stage-zero-marker"
        const val DEVICE_PREFERENCES = "stage-zero-device-marker"
    }
}
