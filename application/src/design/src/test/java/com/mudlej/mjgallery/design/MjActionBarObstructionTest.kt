package com.mudlej.mjgallery.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MjActionBarObstructionTest {
    @Test
    fun `publishes the tallest bar and keeps the remaining height until disposed`() {
        val obstruction = MjActionBarObstruction()
        val first = MjActionBarObstruction.Token()
        obstruction.registerBar(first)
        obstruction.updateBar(first, 120)
        assertEquals(120, obstruction.heightPx)

        val second = MjActionBarObstruction.Token()
        obstruction.registerBar(second)
        assertEquals(120, obstruction.heightPx)
        obstruction.updateBar(second, 180)
        assertEquals(180, obstruction.heightPx)

        obstruction.updateBar(second, 90)
        assertEquals(120, obstruction.heightPx)

        obstruction.unregisterBar(first)
        assertEquals(90, obstruction.heightPx)

        obstruction.unregisterBar(second)
        assertEquals(0, obstruction.heightPx)
    }
}
