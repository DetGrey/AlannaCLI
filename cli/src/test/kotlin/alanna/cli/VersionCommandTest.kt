package alanna.cli

import alanna.cli.update.InstallChannel
import alanna.cli.update.UpdateNotifier
import com.github.ajalt.clikt.testing.test
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration
import kotlin.test.assertEquals

/**
 * Unit tests for [VersionCommand] (`alanna version`).
 */
class VersionCommandTest {

    /**
     * Verifies that `alanna version` prints the same line as `alanna --version` without checking GitHub.
     */
    @Test
    fun `prints the installed version`() {
        val command = VersionCommand()
        command.checkForUpdates = { error("Printing the version does not check for updates") }

        val result = command.test(emptyList<String>())

        assertEquals("alanna version ${AlannaVersion.CURRENT}", result.stdout.trim())
    }

    /**
     * Verifies that `--check` reports the package status without using validation or the daily stamp.
     */
    @ParameterizedTest
    @CsvSource(
        "0.3.1, 0, 'Alanna 0.3.1 is available. You''re running 0.3.0. Upgrade with `scoop update alanna`.'",
        "0.3.0, 0, 'Alanna 0.3.0 is up to date.'",
        "0.2.2, 0, 'You''re running Alanna 0.3.0. The latest published package is 0.2.2.'",
        "malformed, 2, 'Could not check the published Alanna version on GitHub.'",
        ", 2, 'Could not check the published Alanna version on GitHub.'"
    )
    fun `reports explicit update checks`(latestVersion: String?, expectedStatus: Int, expectedMessage: String) {
        val notifier = UpdateNotifier(
            isInteractive = { error("Explicit checks do not require a terminal") },
            isCi = { error("Explicit checks do not depend on CI detection") },
            detectChannel = { InstallChannel.SCOOP },
            currentVersion = "0.3.0",
            cacheDirectory = { error("Explicit checks do not use the daily stamp") },
            fetchVersion = { timeout ->
                assertEquals(Duration.ofSeconds(5), timeout)
                latestVersion
            }
        )
        val command = VersionCommand()
        command.checkForUpdates = notifier::checkNow

        val result = command.test(listOf("--check"))

        assertEquals(expectedStatus, result.statusCode)
        if (expectedStatus == AlannaCommand.EXIT_CODE_OK) {
            assertEquals(expectedMessage, result.stdout.trim())
            assertEquals("", result.stderr)
        } else {
            assertEquals(expectedMessage, result.stderr.trim())
            assertEquals("", result.stdout)
        }
    }
}
