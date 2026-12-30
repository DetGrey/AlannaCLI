package alanna.cli

import com.github.ajalt.clikt.testing.test
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [CacheCommand] and [ClearCacheCommand] (`alanna cache clear`). The cache is
 * replaced, so the user's real cache is never touched.
 */
class CacheCommandTest {

    /**
     * Runs `alanna cache clear` with [arguments] and a fake cache that returns [deleted] files.
     */
    private fun runClear(
        arguments: List<String>,
        deleted: Int = 0,
        onClear: (ClearCacheCommand.CacheScope) -> Unit = {}
    ) = CacheCommand(ClearCacheCommand { scope -> onClear(scope); deleted to Path.of("cache-dir") })
        .test(listOf("clear") + arguments)

    /**
     * Verifies that the argument is read as the frame, file or whole cache to delete.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("clearCacheScopes")
    fun `reads the cache scope from the argument`(value: String, expected: ClearCacheCommand.CacheScope) {
        var scope: ClearCacheCommand.CacheScope? = null

        runClear(listOf(value), onClear = { scope = it })

        assertEquals(expected, scope)
    }

    /**
     * Verifies that it reports how many responses were deleted, for what and from which folder.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "all, 3, Deleted 3 cached Figma responses from",
        "https://www.figma.com/design/abc123/App, 1, Deleted 1 cached Figma response for file abc123 from",
        "https://www.figma.com/design/abc123/App?node-id=108-559, 0, Deleted 0 cached Figma responses for frame 108:559 in file abc123 from"
    )
    fun `reports what was deleted`(value: String, deleted: Int, expectedStart: String) {
        val result = runClear(listOf(value), deleted = deleted)

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        assertEquals("$expectedStart ${Path.of("cache-dir")}.", result.stdout.trim())
    }

    /**
     * Verifies that a blank value, a local file or another link is a usage error and nothing is deleted.
     */
    @ParameterizedTest(name = "{index}: {1}")
    @CsvSource(
        "' ', needs a Figma or Penpot URL",
        "figma/screen.json, Local JSON files are not cached",
        "https://example.com/design, Invalid Figma URL"
    )
    fun `rejects an invalid value`(value: String, expectedMessage: String) {
        val result = runClear(listOf(value), onClear = { error("An invalid value must prevent clearing the cache") })

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains(expectedMessage), result.stderr)
    }

    /**
     * Verifies that `alanna cache clear` without a value asks for it and deletes nothing.
     */
    @Test
    fun `asks for the value when it is missing`() {
        val result = runClear(emptyList(), onClear = { error("A missing value must prevent clearing the cache") })

        assertTrue(result.stderr.contains("missing argument"), result.stderr)
    }

    /**
     * Verifies that `alanna cache` without a subcommand lists `clear` instead of deleting anything.
     */
    @Test
    fun `lists its commands when none is given`() {
        val result = CacheCommand(ClearCacheCommand { error("The group alone must not clear the cache") })
            .test(emptyList<String>())

        assertTrue(result.output.contains("clear"), result.output)
    }

    companion object {
        /**
         * Supplies the cases for `reads the cache scope from the argument`.
         */
        @JvmStatic
        fun clearCacheScopes(): Stream<Arguments> = Stream.of(
            Arguments.of("all", ClearCacheCommand.CacheScope.All),
            Arguments.of("https://www.figma.com/design/abc123/App", ClearCacheCommand.CacheScope.FigmaFile("abc123")),
            Arguments.of(
                "https://www.figma.com/design/abc123/App?node-id=108-559",
                ClearCacheCommand.CacheScope.FigmaFrame("abc123", "108:559")
            )
        )
    }
}
