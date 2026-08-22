package com.mudlej.mjgallery.diagnostics

import android.os.Build
import android.util.Log
import com.mudlej.mjgallery.BuildConfig
import java.util.concurrent.atomic.AtomicLong

fun interface DiagnosticEncodedMirror {
    fun accept(record: EncodedDiagnosticRecord)
}

class BuildVariantDiagnosticMirror : DiagnosticEncodedMirror {
    private val benchmarkInfo = AtomicLong()
    private val benchmarkWarnings = AtomicLong()
    private val benchmarkErrors = AtomicLong()

    override fun accept(record: EncodedDiagnosticRecord) {
        if (BuildConfig.DEBUG) {
            Log.d(LOG_TAG, record.ndjson)
        }
        if (BuildConfig.BUILD_TYPE == BENCHMARK_BUILD_TYPE) {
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
        const val BENCHMARK_BUILD_TYPE = "benchmark"
    }
}

internal object AndroidDiagnosticFacts {
    fun read(): DiagnosticExportFacts = DiagnosticExportFacts(
        appVersion = SafeIdentifier.checked(BuildConfig.VERSION_NAME.replace(NON_IDENTIFIER, "_")),
        buildType = SafeIdentifier.sanitizedSystemFact(BuildConfig.BUILD_TYPE),
        androidSdk = Build.VERSION.SDK_INT,
        manufacturer = SafeIdentifier.sanitizedSystemFact(Build.MANUFACTURER.orEmpty()),
        model = SafeIdentifier.sanitizedSystemFact(Build.MODEL.orEmpty()),
        supportedAbis = Build.SUPPORTED_ABIS.orEmpty().take(8).map(SafeIdentifier::sanitizedSystemFact),
    )

    private val NON_IDENTIFIER = Regex("[^A-Za-z0-9_-]")
}
