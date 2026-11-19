package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrivateShareAgeTest {
    @Test fun `a copy dated slightly ahead of the clock stays live and the lifetime still bounds it`() {
        assertTrue(privateShareAgeLive(-10_000))
        assertTrue(privateShareAgeLive(0))
        assertTrue(privateShareAgeLive(PRIVATE_SHARE_LIFETIME_MS - 1))
        assertFalse(privateShareAgeLive(PRIVATE_SHARE_LIFETIME_MS))
        assertFalse(privateShareAgeLive(-PRIVATE_SHARE_LIFETIME_MS - 1))
    }
}
