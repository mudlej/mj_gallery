package com.mudlej.mjgallery.preferences

import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TimelineGridPreferenceMappingTest {
    @Test
    fun `missing stored values preserve automatic defaults`() {
        TimelineGridProfile.entries.forEach { profile ->
            assertEquals(
                TimelineGridColumnChoice.AUTOMATIC,
                decodeTimelineGridColumnChoice(storedValue = null, profile = profile),
            )
        }
    }

    @Test
    fun `stored values decode only inside their profile range`() {
        assertEquals(
            TimelineGridColumnChoice.FIVE,
            decodeTimelineGridColumnChoice("FIVE", TimelineGridProfile.COMPACT),
        )
        assertEquals(
            TimelineGridColumnChoice.TEN,
            decodeTimelineGridColumnChoice("TEN", TimelineGridProfile.EXPANDED),
        )
        assertNull(decodeTimelineGridColumnChoice("SIX", TimelineGridProfile.COMPACT))
        assertNull(decodeTimelineGridColumnChoice("UNKNOWN", TimelineGridProfile.EXPANDED))
    }
}
