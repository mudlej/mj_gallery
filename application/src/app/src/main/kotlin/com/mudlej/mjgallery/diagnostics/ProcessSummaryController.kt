package com.mudlej.mjgallery.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticClock
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticKeyMaterial
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticKeyMaterialSource
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticRandom
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryFailure
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryFailureCode
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryPlatform
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.security.SecureRandom
import java.util.Base64

internal object AndroidDiagnosticClock : DiagnosticClock {
    override fun wallTimeMillis(): Long = System.currentTimeMillis()
    override fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()
}
class SecureDiagnosticRandom : DiagnosticRandom, DiagnosticKeyMaterialSource {
    private val random = SecureRandom()

    override fun nextBytes(size: Int): ByteArray {
        require(size >= 0)
        return ByteArray(size).also(random::nextBytes)
    }

    override fun newHmacSha256Key(): DiagnosticKeyMaterial =
        DiagnosticKeyMaterial.from(nextBytes(DiagnosticKeyMaterial.HMAC_SHA_256_KEY_BYTES))
}

internal class RandomDiagnosticIdGenerator(
    private val random: DiagnosticRandom,
) : DiagnosticIdGenerator {
    override fun nextId(): DiagnosticId {
        val value = Base64.getUrlEncoder().withoutPadding().encodeToString(random.nextBytes(ID_BYTES))
        return DiagnosticId.create(value).fold(
            { error("Generated diagnostic ID violated the opaque ID invariant: $it") },
            { it },
        )
    }

    private companion object {
        const val ID_BYTES = 16
    }
}

internal class AndroidProcessSummaryPlatform(
    context: Context,
    private val idGenerator: DiagnosticIdGenerator,
) : ProcessSummaryPlatform {
    private val activityManager = context.getSystemService(ActivityManager::class.java)

    override fun setSummary(payload: ByteArray): Either<ProcessSummaryFailure, Unit> {
        require(payload.size <= 128)
        return try {
            activityManager.setProcessStateSummary(payload.copyOf())
            Unit.right()
        } catch (_: RuntimeException) {
            ProcessSummaryFailure(
                ProcessSummaryFailureCode.PLATFORM_UNAVAILABLE,
                idGenerator.nextId(),
            ).left()
        }
    }
}
