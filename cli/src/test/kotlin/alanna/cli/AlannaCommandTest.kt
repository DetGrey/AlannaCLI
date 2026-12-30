package alanna.cli

import com.github.ajalt.clikt.core.PrintMessage
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.testing.test
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit tests for the root [AlannaCommand]: `--version` and the messages for a missing or
 * unknown command.
 */
class AlannaCommandTest {

    /**
     * Creates the root command with subcommands that fail the test if they validate, fetch,
     * clear the cache or check for updates.
     */
    private fun rootCommand(): AlannaCommand = AlannaCommand(
        checkCommand = CheckCommand(orchestratorFactory = { error("The root command does not validate") }),
        fetchCommand = FetchCommand(downloadFigmaFrame = { _, _ -> error("The root command does not fetch") }),
        cacheCommand = CacheCommand(ClearCacheCommand { error("The root command does not clear the cache") }),
        versionCommand = VersionCommand().apply { checkForUpdates = { error("The root command does not check for updates") } }
    )

    /**
     * Checks that `--version` flag outputs the current semantic version.
     */
    @Test
    fun `parses version flag and prints current version`() {
        val exception = assertFailsWith<PrintMessage> {
            rootCommand().parse(listOf("--version"))
        }
        assertEquals(exception.message?.contains(AlannaVersion.CURRENT), true)
    }

    /**
     * Verifies that `alanna` without a command names the commands, with exit code 2.
     */
    @Test
    fun `asks for a command when none is given`() {
        val result = rootCommand().test(emptyList<String>())

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("Missing command. To compare a screen with its design, run: alanna check"), result.stderr)
    }

    /**
     * Verifies that words where the command should be, e.g. the form from before `check` existed,
     * point to `alanna check`. Only the message is checked: Clikt gives these errors status 1,
     * and `main` exits with 2 for every usage error.
     */
    @ParameterizedTest
    @ValueSource(strings = ["Screen.kt", "Screen.kt figma/screen.json"])
    fun `points words without a command to alanna check`(arguments: String) {
        val result = rootCommand().test(arguments.split(" "))

        assertTrue(result.stderr.contains("Unknown command"), result.stderr)
        assertTrue(result.stderr.contains("alanna check <source> <design>"), result.stderr)
    }

    /**
     * Verifies that the flags replaced by `alanna cache clear` and `alanna version --check` no longer exist.
     */
    @ParameterizedTest
    @ValueSource(strings = ["--clear-cache=all", "--check-for-updates"])
    fun `rejects the removed root flags`(argument: String) {
        val result = rootCommand().test(listOf(argument))

        assertTrue(result.stderr.contains("no such option"), result.stderr)
    }
}
