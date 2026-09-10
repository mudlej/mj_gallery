package com.mudlej.mjgallery.diagnostics

import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicLong

internal fun interface DiagnosticEncodedMirror {
    fun accept(record: EncodedDiagnosticRecord)
}

internal class BuildVariantDiagnosticMirror(
    private val mirrorToLogcat: Boolean,
    private val collectBenchmarkCounts: Boolean,
) : DiagnosticEncodedMirror {
    private val benchmarkInfo = AtomicLong()
    private val benchmarkWarnings = AtomicLong()
    private val benchmarkErrors = AtomicLong()

    override fun accept(record: EncodedDiagnosticRecord) {
        if (mirrorToLogcat) {
            Log.d(LOG_TAG, record.ndjson)
        }
        if (collectBenchmarkCounts) {
            when (record.severity) {
                EncodedSeverity.INFO -> benchmarkInfo.incrementAndGet()
                EncodedSeverity.WARNING -> benchmarkWarnings.incrementAndGet()
                EncodedSeverity.ERROR -> benchmarkErrors.incrementAndGet()
            }
        }
    }

    internal fun benchmarkSnapshot(): SeverityCounts = SeverityCounts(
        benchmarkInfo.get(),
        benchmarkWarnings.get(),
        benchmarkErrors.get(),
    )

    private companion object {
        const val LOG_TAG = "MJDiagnostics"
    }
}

internal object AndroidDiagnosticFacts {
    fun read(applicationFacts: DiagnosticApplicationFacts): DiagnosticExportFacts = DiagnosticExportFacts(
        appVersion = SafeIdentifier.checked(applicationFacts.versionName.replace(NON_IDENTIFIER, "_")),
        buildType = SafeIdentifier.sanitizedSystemFact(applicationFacts.buildType),
        androidSdk = Build.VERSION.SDK_INT,
        manufacturer = SafeIdentifier.sanitizedSystemFact(Build.MANUFACTURER.orEmpty()),
        model = SafeIdentifier.sanitizedSystemFact(Build.MODEL.orEmpty()),
        supportedAbis = Build.SUPPORTED_ABIS.orEmpty().take(8).map(SafeIdentifier::sanitizedSystemFact),
    )

    private val NON_IDENTIFIER = Regex("[^A-Za-z0-9_-]")
}
