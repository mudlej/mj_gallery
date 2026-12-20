package com.mudlej.mjgallery.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class DiagnosticFileProvider : FileProvider() {
    private lateinit var applicationContext: Context

    override fun attachInfo(context: Context, info: ProviderInfo) {
        super.attachInfo(context, info)
        applicationContext = context.applicationContext
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Diagnostic exports are read-only")
        val exportFile = DiagnosticShareRequestFactory.fileForUri(applicationContext, uri)
        val descriptor = super.openFile(uri, mode)
            ?: throw FileNotFoundException("Diagnostic export unavailable")
        val accessible = exportFile.isFile && exportFile.canRead() &&
            DiagnosticExportAccess.isWithinLifetime(
                exportFile.lastModified(),
                System.currentTimeMillis(),
            )
        if (!accessible) {
            try {
                descriptor.close()
            } catch (_: java.io.IOException) {
            }
            DiagnosticShareRequestFactory.revoke(applicationContext, uri)
            throw FileNotFoundException("Diagnostic export unavailable")
        }
        return descriptor
    }
}

data class DiagnosticShareRequest(
    val chooserIntent: Intent,
    val contentUri: Uri,
)

internal class LocalDiagnosticShareValidator(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val idGenerator: DiagnosticIdGenerator,
    private val diagnosticSink: DiagnosticSink?,
) : DiagnosticShareValidator {
    override suspend fun validate(
        export: DiagnosticExport,
    ): Either<DiagnosticShareValidationFailure, DiagnosticShareRequest> = withContext(ioDispatcher) {
        try {
            DiagnosticShareRequestFactory.create(context, export).right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: DiagnosticShareRequestException) {
            failure(failure.code).left()
        } catch (_: IOException) {
            failure(DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE).left()
        } catch (_: SecurityException) {
            failure(DiagnosticShareValidationFailureCode.PROVIDER_UNAVAILABLE).left()
        }
    }

    private fun failure(code: DiagnosticShareValidationFailureCode): DiagnosticShareValidationFailure {
        val diagnosticId = idGenerator.nextId()
        diagnosticSink?.record(
            DiagnosticEvent.ExternalFailure(
                component = DiagnosticComponent.EXPORT,
                failureCode = when (code) {
                    DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE ->
                        DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE
                    DiagnosticShareValidationFailureCode.PROVIDER_UNAVAILABLE ->
                        DiagnosticExternalFailureCode.PROVIDER_UNAVAILABLE
                },
                severity = DiagnosticSeverity.WARNING,
                diagnosticId = diagnosticId,
            ),
        )
        return DiagnosticShareValidationFailure(code = code, diagnosticId = diagnosticId)
    }
}

private class DiagnosticShareRequestException(
    val code: DiagnosticShareValidationFailureCode,
    cause: Throwable? = null,
) : IllegalArgumentException(null, cause)

object DiagnosticShareRequestFactory {
    const val MIME_TYPE: String = "application/zip"
    private const val AUTHORITY_SUFFIX = ".diagnostics"
    private const val FILE_PROVIDER_ROOT = "diagnostic_exports"
    private val EXPORT_FILE_NAME = Regex("diagnostic-[A-Za-z0-9_-]{1,96}\\.zip")

    fun create(context: Context, export: DiagnosticExport): DiagnosticShareRequest {
        val nowWallMillis = System.currentTimeMillis()
        if (nowWallMillis >= export.expiresAtEpochMillis) {
            throw DiagnosticShareRequestException(
                DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
            )
        }
        return create(
            context,
            File(context.cacheDir, "$DIAGNOSTIC_EXPORT_DIRECTORY/diagnostic-${export.handle.value}.zip"),
            nowWallMillis,
        )
    }

    private fun create(context: Context, exportFile: File, nowWallMillis: Long): DiagnosticShareRequest {
        val canonicalFile = checkedExportFile(
            context,
            exportFile,
            requireAccessible = true,
            nowWallMillis = nowWallMillis,
        )
        val uri = try {
            FileProvider.getUriForFile(
                context,
                context.packageName + AUTHORITY_SUFFIX,
                canonicalFile,
            )
        } catch (failure: IllegalArgumentException) {
            throw DiagnosticShareRequestException(
                DiagnosticShareValidationFailureCode.PROVIDER_UNAVAILABLE,
                failure,
            )
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(context.getString(R.string.diagnostics_export_clip_label), uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return DiagnosticShareRequest(
            chooserIntent = Intent.createChooser(sendIntent, null),
            contentUri = uri,
        )
    }
    internal fun fileForUri(context: Context, uri: Uri): File {
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != FILE_PROVIDER_ROOT || !EXPORT_FILE_NAME.matches(segments[1])) {
            throw FileNotFoundException("Diagnostic export path unavailable")
        }
        return try {
            checkedExportFile(
                context,
                File(context.cacheDir, "$DIAGNOSTIC_EXPORT_DIRECTORY/${segments[1]}"),
                requireAccessible = false,
            )
        } catch (_: DiagnosticShareRequestException) {
            throw FileNotFoundException("Diagnostic export path unavailable")
        }
    }

    internal fun revoke(context: Context, exportFile: File, applicationId: String = context.packageName) {
        val canonicalFile = try {
            checkedExportFile(context, exportFile, requireAccessible = false)
        } catch (_: IllegalArgumentException) {
            return
        }
        val uri = try {
            FileProvider.getUriForFile(
                context,
                applicationId + AUTHORITY_SUFFIX,
                canonicalFile,
            )
        } catch (_: IllegalArgumentException) {
            return
        } catch (_: SecurityException) {
            return
        }
        revoke(context, uri)
    }

    internal fun revoke(context: Context, uri: Uri) {
        try {
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun checkedExportFile(
        context: Context,
        exportFile: File,
        requireAccessible: Boolean,
        nowWallMillis: Long = System.currentTimeMillis(),
    ): File {
        val exportRoot = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY).canonicalFile
        val canonicalFile = exportFile.canonicalFile
        if (!EXPORT_FILE_NAME.matches(canonicalFile.name) || canonicalFile.parentFile != exportRoot) {
            throw DiagnosticShareRequestException(
                DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
            )
        }
        if (
            requireAccessible &&
            !(canonicalFile.isFile &&
                canonicalFile.canRead() &&
                DiagnosticExportAccess.isWithinLifetime(canonicalFile.lastModified(), nowWallMillis))
        ) {
            throw DiagnosticShareRequestException(
                DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
            )
        }
        return canonicalFile
    }
}
