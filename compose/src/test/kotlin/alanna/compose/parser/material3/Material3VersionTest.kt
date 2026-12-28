package alanna.compose.parser.material3

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests reading Material 3 version text and choosing the default values of a version.
 */
class Material3VersionTest {

    /**
     * Checks that version text with or without a patch or pre-release suffix is read.
     */
    @ParameterizedTest(name = "reads {0} as {1}")
    @CsvSource("1.3, 1.3", "1.3.2, 1.3.2", "1.4.0-alpha05, 1.4.0", " 1.5.0 , 1.5.0")
    fun `reads version text`(text: String, expected: String) {
        assertEquals(expected, Material3Version.parse(text).toString())
    }

    /**
     * Checks that text that is not a version gives `null`, so the CLI can report a usage error.
     */
    @ParameterizedTest(name = "rejects \"{0}\"")
    @ValueSource(strings = ["", "1", "latest", "1.x", "v1.3", "1.3.2.1"])
    fun `rejects text that is not a version`(text: String) {
        assertNull(Material3Version.parse(text))
    }

    /**
     * Checks that a supported version uses its own minor version and that other versions use the
     * nearest supported one.
     */
    @ParameterizedTest(name = "uses the defaults of {1} for {0}")
    @CsvSource(
        "1.0.1, 1.3",
        "1.2.1, 1.3",
        "1.3, 1.3",
        "1.3.2, 1.3",
        "1.4.0, 1.4",
        "1.5.0, 1.5",
        "1.6.0, 1.5",
        "2.0, 1.5"
    )
    fun `chooses the defaults of the nearest supported version`(version: String, expected: String) {
        val defaults = Material3Defaults.forVersion(Material3Version.parse(version))

        assertEquals(expected, defaults.version.toString())
    }

    /**
     * Checks that no version gives the values of 1.4.
     */
    @Test
    fun `uses the values of 1_4 when no version is given`() {
        assertEquals("1.4", Material3Defaults.forVersion(null).version.toString())
    }
}
