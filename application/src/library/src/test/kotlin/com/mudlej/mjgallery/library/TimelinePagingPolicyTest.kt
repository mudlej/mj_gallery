package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TimelinePagingPolicyTest {
    @Test
    fun `deep timeline paging is finite placeholder free and has no jump semantics`() {
        assertEquals(60, DEEP_TIMELINE_PAGING_CONFIG.pageSize)
        assertEquals(60, DEEP_TIMELINE_PAGING_CONFIG.initialLoadSize)
        assertEquals(60, DEEP_TIMELINE_PAGING_CONFIG.prefetchDistance)
        assertEquals(300, DEEP_TIMELINE_PAGING_CONFIG.maxSize)
        assertFalse(DEEP_TIMELINE_PAGING_CONFIG.enablePlaceholders)
        assertEquals(PagingSource.LoadResult.Page.COUNT_UNDEFINED, DEEP_TIMELINE_PAGING_CONFIG.jumpThreshold)
    }
}
