package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StillOutputNameTest {
    @Test fun aHeifBrandedFileListedAsHeicIsWrittenAsHeic() {
        assertEquals(StillOutput.HEIC, StillOutput.HEIF.listedAs("image/heic"))
        assertEquals(StillOutput.HEIC, StillOutput.HEIF.listedAs("IMAGE/HEIC"))
        assertEquals(StillOutput.HEIF, StillOutput.HEIC.listedAs("image/heif"))
    }

    @Test fun withoutAListedTypeTheSniffedNameStays() {
        assertEquals(StillOutput.HEIF, StillOutput.HEIF.listedAs(null))
        assertEquals(StillOutput.HEIC, StillOutput.HEIC.listedAs("application/octet-stream"))
    }

    @Test fun otherFormatsNeverChange() {
        for (output in StillOutput.entries.filter { it != StillOutput.HEIC && it != StillOutput.HEIF }) {
            assertEquals(output, output.listedAs("image/heic"))
            assertEquals(output, output.listedAs("image/heif"))
        }
    }
}
