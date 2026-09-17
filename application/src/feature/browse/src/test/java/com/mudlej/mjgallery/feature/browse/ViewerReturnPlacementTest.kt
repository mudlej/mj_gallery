package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerReturnPlacementTest {
    @Test fun `read start and page presentation do not acknowledge physical placement`() {
        val owner = ViewerReturnPlacement()
        val request = request("one")
        owner.begin(request)
        owner.resolving()
        owner.placed(request.id, 1, request.position.key)
        assertNull(owner.state.value?.receipt)
        owner.resolved(2, request.position.key)
        assertNull(owner.state.value?.receipt)
        owner.placed(request.id, 1, request.position.key)
        assertNull(owner.state.value?.receipt)
        owner.placed(request.id, 2, request.position.key)
        assertEquals(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED), owner.state.value?.receipt)
    }

    @Test fun `superseded receipts and old generation placement cannot finish an unchanged key`() {
        val owner = ViewerReturnPlacement()
        val first = request("one")
        owner.begin(first)
        owner.resolved(1, first.position.key)
        val second = request("two")
        owner.begin(second)
        owner.resolved(2, second.position.key)
        owner.placed(first.id, 2, first.position.key)
        owner.placed(second.id, 1, second.position.key)
        assertNull(owner.state.value?.receipt)
        owner.placed(second.id, 2, second.position.key)
        assertEquals(ViewerReturnOutcome.PLACED, owner.state.value?.receipt?.outcome)
        assertFalse(owner.begin(second))
    }

    @Test fun `deleted key is terminal fallback only after surviving target placement`() {
        val owner = ViewerReturnPlacement()
        owner.begin(request("gone"))
        val survivor = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull())
        owner.resolved(1, survivor)
        assertNull(owner.state.value?.receipt)
        owner.placed("gone", 1, survivor)
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, owner.state.value?.receipt?.outcome)
        owner.fallback()
        owner.cancel()
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, owner.state.value?.receipt?.outcome)
    }

    private fun request(id: String) = ViewerReturnRequest(id, MediaCollection(MediaCollectionMembership.Timeline),
        TimelinePosition(1000, 1, requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())))
}
