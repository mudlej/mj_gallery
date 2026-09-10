package com.mudlej.mjgallery.feature.settings

import arrow.core.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PackagedLicenseInventoryTest {
    @Test
    fun `reviewed sorted inventory joins exact notice bodies and formats coordinates`() {
        val result = parsePackagedLicenseInventory(
            index = listOf(
                "coordinate\tlicense\tcopyright\tsource\tlicenseText",
                "a.group:first:1.0\tApache-2.0\tCopyright A\thttps://a.invalid\tlicenses/apache.txt",
                "b.group:second:abc123\tBSD-3-Clause\tCopyright B\thttps://b.invalid\tlicenses/bsd.txt",
            ).joinToString("\n"),
            notices = """
                ===== licenses/apache.txt =====

                Apache body
                ===== licenses/bsd.txt =====

                BSD body
            """.trimIndent(),
        )

        assertInstanceOf(Either.Right::class.java, result)
        val first = result.getOrNull()!!.first()
        assertEquals("a.group:first", first.componentName)
        assertEquals("1.0", first.exactVersionOrRevision)
        assertEquals("Apache body", first.licenseText)
    }

    @Test
    fun `missing text duplicate text malformed row and unsorted inventory fail closed`() {
        val header = "coordinate\tlicense\tcopyright\tsource\tlicenseText"
        val validNotice = "===== license.txt =====\n\nBody"
        val malformed = listOf(
            "$header\na:b:1\tMIT\tCopyright\thttps://a.invalid\tmissing.txt" to validNotice,
            "$header\na:b:1\tMIT\tCopyright\thttps://a.invalid" to validNotice,
            "$header\nb:b:1\tMIT\tCopyright\thttps://b.invalid\tlicense.txt\na:a:1\tMIT\tCopyright\thttps://a.invalid\tlicense.txt" to validNotice,
            "$header\na:b:1\tMIT\tCopyright\thttps://a.invalid\tlicense.txt" to
                "$validNotice\n===== license.txt =====\n\nOther",
        )

        malformed.forEach { (index, notices) ->
            assertEquals(
                LicenseInventoryFailure.MALFORMED,
                (parsePackagedLicenseInventory(index, notices) as Either.Left).value,
            )
        }
    }
}
