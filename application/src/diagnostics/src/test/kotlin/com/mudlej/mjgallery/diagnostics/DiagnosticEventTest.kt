package com.mudlej.mjgallery.diagnostics

import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.OperationId

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DiagnosticEventTest {
    @Test
    fun `closed event variants expose fixed code category and derived severity`() {
        val events = listOf(
            DiagnosticEvent.ExternalFailure(
                component = DiagnosticComponent.MEDIA_STORE,
                failureCode = DiagnosticExternalFailureCode.PROVIDER_UNAVAILABLE,
                severity = DiagnosticSeverity.WARNING,
                diagnosticId = diagnosticId(),
            ),
            DiagnosticEvent.OperationTransition(
                operationId = operationId(),
                phase = DiagnosticOperationPhase.FAILED,
                transition = DiagnosticOperationTransition.FAILED,
            ),
            DiagnosticEvent.RecoveryTransition(
                transition = DiagnosticRecoveryTransition.BLOCKED,
                phase = DiagnosticOperationPhase.UNRESOLVED,
            ),
            DiagnosticEvent.OwnerLifecycle(
                DiagnosticOwner.DIAGNOSTIC_RECORDER,
                DiagnosticLifecycleState.STARTED,
            ),
            DiagnosticEvent.ResourceState(
                DiagnosticResource.STORAGE,
                DiagnosticResourceState.EXHAUSTED,
            ),
        )

        assertEquals(
            listOf(
                DiagnosticEventCode.EXTERNAL_FAILURE,
                DiagnosticEventCode.OPERATION_TRANSITION,
                DiagnosticEventCode.RECOVERY_TRANSITION,
                DiagnosticEventCode.OWNER_LIFECYCLE,
                DiagnosticEventCode.RESOURCE_STATE,
            ),
            events.map(DiagnosticEvent::code),
        )
        assertEquals(DiagnosticSeverity.ERROR, events[1].severity)
        assertEquals(DiagnosticSeverity.WARNING, events[2].severity)
        assertEquals(DiagnosticSeverity.INFO, events[3].severity)
        assertEquals(DiagnosticSeverity.ERROR, events[4].severity)
    }

    @Test
    fun `raw media identity is replaced by an epoch tagged opaque token before persistence`() {
        val rawKey = (MediaKey.create("external", MediaKind.IMAGE, 42) as Either.Right).value
        val ingress = DiagnosticEvent.ExternalFailure(
            component = DiagnosticComponent.MEDIA_STORE,
            failureCode = DiagnosticExternalFailureCode.PROVIDER_UNAVAILABLE,
            severity = DiagnosticSeverity.ERROR,
            diagnosticId = diagnosticId(),
            mediaKey = rawKey,
        )
        val expectedToken = MediaDiagnosticToken(
            DiagnosticTokenEpoch(7),
            (OpaqueMediaToken.create("abcdefghijklmnopqrstuv") as Either.Right).value,
        )

        val sanitized = ingress.sanitize { expectedToken }

        val stored = assertInstanceOf(SanitizedDiagnosticEvent.ExternalFailure::class.java, sanitized)
        assertEquals(expectedToken, stored.mediaToken)
        assertFalse(stored.javaClass.declaredFields.any { it.type == MediaKey::class.java })
        assertNull(stored.operationId)
    }

    @Test
    fun `opaque IDs and stable frame codes reject user text and path shaped controls`() {
        assertInstanceOf(Either.Left::class.java, DiagnosticId.create("a user message"))
        assertInstanceOf(Either.Left::class.java, OperationId.create("content://media/42"))
        assertInstanceOf(Either.Left::class.java, DiagnosticFrameCode.create("/storage/emulated/0/photo.jpg"))
        assertInstanceOf(Either.Left::class.java, ProcessExitFingerprint.create(""))
        assertInstanceOf(Either.Left::class.java, OpaqueMediaToken.create("too-short"))
    }

    @Test
    fun `schema and export bounds reject plausible persistence defects`() {
        val event = DiagnosticEvent.OwnerLifecycle(
            DiagnosticOwner.APPLICATION,
            DiagnosticLifecycleState.CREATED,
        ).sanitize { error("No MediaKey is present") }
        val buildId = (DiagnosticBuildId.create("release_1") as Either.Right).value

        assertThrows(IllegalArgumentException::class.java) {
            StoredDiagnosticRecord(2, buildId, 0, 0, event)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticExport(
                handle = (DiagnosticExportHandle.create("export_1") as Either.Right).value,
                createdAtEpochMillis = 0,
                expiresAtEpochMillis = 1,
                byteCount = DiagnosticExport.MAX_EXPORT_BYTES + 1,
                eventCount = 0,
                review = DiagnosticExportReview,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticEvent.ExternalFailure(
                component = DiagnosticComponent.FILE_STORAGE,
                failureCode = DiagnosticExternalFailureCode.WRITE_FAILED,
                severity = DiagnosticSeverity.INFO,
                diagnosticId = diagnosticId(),
            )
        }
    }

    @Test
    fun `export review is the exact closed category declaration`() {
        assertEquals(
            setOf(
                DiagnosticExportIncludedCategory.MANIFEST,
                DiagnosticExportIncludedCategory.STRUCTURED_EVENTS,
                DiagnosticExportIncludedCategory.SANITIZED_PROCESS_EXIT_EVIDENCE,
                DiagnosticExportIncludedCategory.UNRESOLVED_OPERATION_PHASES,
                DiagnosticExportIncludedCategory.ALLOWLISTED_APP_BUILD_DEVICE_FACTS,
                DiagnosticExportIncludedCategory.EXPORT_REVIEW_DECLARATION,
            ),
            DiagnosticExportReview.includedCategories,
        )
        assertEquals(
            setOf(
                DiagnosticExportExcludedCategory.MEDIA_BYTES,
                DiagnosticExportExcludedCategory.THUMBNAILS_AND_PREVIEWS,
                DiagnosticExportExcludedCategory.FILENAMES,
                DiagnosticExportExcludedCategory.FILE_PATHS,
                DiagnosticExportExcludedCategory.CONTENT_URIS,
                DiagnosticExportExcludedCategory.CAPTIONS,
                DiagnosticExportExcludedCategory.SEARCH_TEXT,
                DiagnosticExportExcludedCategory.USER_ENTERED_TEXT,
                DiagnosticExportExcludedCategory.MEDIA_METADATA_VALUES,
                DiagnosticExportExcludedCategory.EXCEPTION_MESSAGES,
                DiagnosticExportExcludedCategory.CLIPBOARD_CONTENT,
                DiagnosticExportExcludedCategory.SHARE_TARGETS,
                DiagnosticExportExcludedCategory.RAW_SYSTEM_TRACES,
                DiagnosticExportExcludedCategory.RAW_MEDIA_KEYS,
                DiagnosticExportExcludedCategory.RAW_HMAC_KEY_MATERIAL,
            ),
            DiagnosticExportReview.excludedCategories,
        )
    }

    private fun diagnosticId(): DiagnosticId =
        (DiagnosticId.create("diagnostic_1") as Either.Right).value

    private fun operationId(): OperationId =
        (OperationId.create("operation_1") as Either.Right).value
}
