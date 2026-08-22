package com.mudlej.mjgallery.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.mudlej.mjgallery.BuildConfig
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExport
import java.io.File
import java.io.FileNotFoundException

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

object DiagnosticShareRequestFactory {
    const val MIME_TYPE: String = "application/zip"
    private const val AUTHORITY_SUFFIX = ".diagnostics"
    private const val EXPORT_DIRECTORY = "diagnostic-exports"
    private const val FILE_PROVIDER_ROOT = "diagnostic_exports"
    private val EXPORT_FILE_NAME = Regex("diagnostic-[A-Za-z0-9_-]{1,96}\\.zip")

    fun create(context: Context, export: DiagnosticExport): DiagnosticShareRequest {
        val nowWallMillis = System.currentTimeMillis()
        require(nowWallMillis < export.expiresAtEpochMillis) {
            "Diagnostic export expired"
        }
        return create(
            context,
            File(context.cacheDir, "$EXPORT_DIRECTORY/diagnostic-${export.handle.value}.zip"),
            nowWallMillis,
        )
    }

    fun create(context: Context, exportFile: File): DiagnosticShareRequest =
        create(context, exportFile, System.currentTimeMillis())

    private fun create(context: Context, exportFile: File, nowWallMillis: Long): DiagnosticShareRequest {
        val canonicalFile = checkedExportFile(
            context,
            exportFile,
            requireAccessible = true,
            nowWallMillis = nowWallMillis,
        )
        val uri = FileProvider.getUriForFile(
            context,
            BuildConfig.APPLICATION_ID + AUTHORITY_SUFFIX,
            canonicalFile,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("MJ Gallery diagnostic export", uri)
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
                File(context.cacheDir, "$EXPORT_DIRECTORY/${segments[1]}"),
                requireAccessible = false,
            )
        } catch (_: IllegalArgumentException) {
            throw FileNotFoundException("Diagnostic export path unavailable")
        }
    }

    internal fun revoke(context: Context, exportFile: File) {
        val canonicalFile = try {
            checkedExportFile(context, exportFile, requireAccessible = false)
        } catch (_: IllegalArgumentException) {
            return
        }
        val uri = try {
            FileProvider.getUriForFile(
                context,
                BuildConfig.APPLICATION_ID + AUTHORITY_SUFFIX,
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
        val exportRoot = File(context.cacheDir, EXPORT_DIRECTORY).canonicalFile
        val canonicalFile = exportFile.canonicalFile
        require(EXPORT_FILE_NAME.matches(canonicalFile.name))
        require(canonicalFile.parentFile == exportRoot) {
            "Diagnostic exports must be direct children of the diagnostic export directory"
        }
        require(
            !requireAccessible ||
                (
                    canonicalFile.isFile &&
                        canonicalFile.canRead() &&
                        DiagnosticExportAccess.isWithinLifetime(canonicalFile.lastModified(), nowWallMillis)
                    )
        ) {
            "Diagnostic export unavailable"
        }
        return canonicalFile
    }
}
