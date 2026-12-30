package alanna.design

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit tests for [DesignProviderId] CLI parsing.
 */
class DesignProviderIdTest {

    /**
     * Verifies that valid CLI provider names resolve case-insensitively and ignore surrounding whitespace.
     */
    @ParameterizedTest(name = "''{0}'' resolves to {1}")
    @CsvSource(
        "figma, FIGMA",
        "FIGMA, FIGMA",
        "' figma ', FIGMA",
        "penpot, PENPOT",
        "Penpot, PENPOT"
    )
    fun `fromCliNameOrNull resolves supported provider names`(raw: String, expected: DesignProviderId) {
        assertEquals(expected, DesignProviderId.fromCliNameOrNull(raw))
    }

    /**
     * Verifies that unknown or blank CLI provider strings return null.
     */
    @ParameterizedTest(name = "''{0}'' returns null")
    @ValueSource(strings = ["", "   ", "sketch", "xd", "auto"])
    fun `fromCliNameOrNull returns null for unsupported provider names`(raw: String) {
        assertNull(DesignProviderId.fromCliNameOrNull(raw))
    }
}
