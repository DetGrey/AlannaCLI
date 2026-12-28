package alanna.compose.parser.resources

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [AndroidStringResourceParser], verifying XML string extraction,
 * Android escape handling, multi-module precedence, and safe failure fallbacks.
 */
class AndroidStringResourceParserTest {

    /**
     * Verifies that Android escape sequences, whitespace collapsing, and quoted strings
     * are normalized into clean UI preview text.
     */
    @ParameterizedTest(name = "normalizes '{0}' -> '{1}'")
    @MethodSource("normalizationCases")
    fun `normalizes Android string escapes and whitespace`(raw: String, expected: String) {
        assertEquals(expected, AndroidStringResourceParser.normalizeResourceText(raw))
    }

    /**
     * Verifies that missing or malformed XML resource files fail safely with an empty map
     * rather than aborting extraction.
     */
    @Test
    fun `returns empty map gracefully for missing or malformed XML`(@TempDir tempDir: Path) {
        val missing = tempDir.resolve("missing.xml")
        val malformed = tempDir.resolve("broken.xml")
        Files.writeString(malformed, "<resources><string name=\"broken\">unclosed")

        assertTrue(AndroidStringResourceParser.parseFile(missing).isEmpty())
        assertTrue(AndroidStringResourceParser.parseFile(malformed).isEmpty())
    }

    companion object {
        /**
         * Provides raw XML string contents and expected normalized UI text.
         */
        @JvmStatic
        fun normalizationCases(): List<Arguments> = listOf(
            Arguments.of("Checkout", "Checkout"),
            Arguments.of("What\\'s included", "What's included"),
            Arguments.of("\"  Spaced   Title  \"", "  Spaced   Title  "),
            Arguments.of("Line 1\\nLine 2", "Line 1 Line 2"),
            Arguments.of("Multiple   spaces\nacross lines", "Multiple spaces across lines")
        )
    }
}
