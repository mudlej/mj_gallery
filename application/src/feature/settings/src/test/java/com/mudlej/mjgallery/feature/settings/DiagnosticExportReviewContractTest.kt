package com.mudlej.mjgallery.feature.settings
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportExcludedCategory
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportIncludedCategory
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticExportReviewContractTest {
    @Test
    fun `preview state carries the one domain review declaration`() {
        val state = DiagnosticExportReviewState(
            review = DiagnosticExportReview,
            phase = DiagnosticExportPhase.REVIEW,
        )

        assertEquals(DiagnosticExportReview, state.review)
        assertEquals(
            DiagnosticExportIncludedCategory.entries.toSet(),
            state.review.includedCategories,
        )
        assertEquals(
            DiagnosticExportExcludedCategory.entries.toSet(),
            state.review.excludedCategories,
        )
        assertTrue(state.review.excludedCategories.contains(DiagnosticExportExcludedCategory.CLIPBOARD_CONTENT))
        assertTrue(state.review.excludedCategories.contains(DiagnosticExportExcludedCategory.SHARE_TARGETS))
        assertTrue(state.review.excludedCategories.contains(DiagnosticExportExcludedCategory.RAW_MEDIA_KEYS))
        assertTrue(state.review.excludedCategories.contains(DiagnosticExportExcludedCategory.RAW_HMAC_KEY_MATERIAL))
    }

    @Test
    fun `only ready phase may expose share action`() {
        DiagnosticExportPhase.entries.forEach { phase ->
            if (phase == DiagnosticExportPhase.READY_TO_SHARE) {
                assertTrue(phase.mayShare)
            } else {
                assertFalse(phase.mayShare)
            }
        }
    }
}
