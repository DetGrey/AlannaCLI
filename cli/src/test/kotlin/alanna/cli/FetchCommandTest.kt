package alanna.cli

import alanna.figma.api.FigmaApiException
import alanna.figma.target.FigmaTarget
import com.github.ajalt.clikt.testing.test
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [FetchCommand] (`alanna fetch`): which frame it asks for, what it writes and
 * how it reports invalid input and Figma errors. The download is replaced, so no request is made.
 */
class FetchCommandTest {

    @TempDir
    lateinit var directory: Path

    /**
     * Runs `alanna fetch` with [arguments] and a download that returns [response] or throws [failure].
     */
    private fun runFetch(
        arguments: List<String>,
        response: String = FRAME_RESPONSE,
        failure: Exception? = null,
        onDownload: (FigmaTarget.Remote, String?) -> Unit = { _, _ -> }
    ) = FetchCommand(downloadFigmaFrame = { target, token ->
        onDownload(target, token)
        failure?.let { throw it }
        response
    }).test(arguments)

    /**
     * Verifies that a link and a file key with --node-id ask Figma for the same frame.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "'https://www.figma.com/design/abc123/App?node-id=1-23', ''",
        "abc123, --node-id=1-23"
    )
    fun `asks Figma for the frame in the link or the file key`(figmaTarget: String, nodeIdArgument: String) {
        var requested: FigmaTarget.Remote? = null
        val arguments = listOfNotNull(figmaTarget, directory.resolve("out.json").toString(), nodeIdArgument.ifEmpty { null })

        runFetch(arguments, onDownload = { target, _ -> requested = target })

        assertEquals(FigmaTarget.Remote(fileKey = "abc123", nodeId = "1:23"), requested)
    }

    /**
     * Verifies that --token is passed on to the download.
     */
    @Test
    fun `passes the token option to the download`() {
        var token: String? = null

        runFetch(listOf(LINK, directory.resolve("out.json").toString(), "--token", "secret"), onDownload = { _, t -> token = t })

        assertEquals("secret", token)
    }

    /**
     * Verifies that the response is written byte for byte, so the file equals what curl would save.
     */
    @Test
    fun `writes the Figma response unchanged`() {
        val output = directory.resolve("profile.json")

        val result = runFetch(listOf(LINK, output.toString()))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        assertEquals(FRAME_RESPONSE, Files.readString(output))
    }

    /**
     * Verifies that missing folders in the output path are created.
     */
    @Test
    fun `creates missing folders for the output file`() {
        val output = directory.resolve("figma/screens/profile.json")

        runFetch(listOf(LINK, output.toString()))

        assertTrue(Files.isRegularFile(output))
    }

    /**
     * Verifies that a new file and a replaced file are reported differently.
     */
    @ParameterizedTest(name = "existing file: {0}")
    @CsvSource(
        "false, 'Saved frame 1:23 from file abc123 to {output}.'",
        "true, 'Saved frame 1:23 from file abc123 to {output} (replaced the existing file).'"
    )
    fun `reports where the frame was saved`(fileExists: Boolean, expected: String) {
        val output = directory.resolve("profile.json")
        if (fileExists) Files.writeString(output, "old design")

        val result = runFetch(listOf(LINK, output.toString()))

        assertEquals(expected.replace("{output}", output.toString()), result.stdout.trim())
    }

    /**
     * Verifies that an existing file is replaced with the new response.
     */
    @Test
    fun `replaces an existing file`() {
        val output = directory.resolve("profile.json")
        Files.writeString(output, "old design")

        runFetch(listOf(LINK, output.toString()))

        assertEquals(FRAME_RESPONSE, Files.readString(output))
    }

    /**
     * Verifies that targets without a frame to fetch are usage errors and nothing is downloaded.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "figma/profile.json, is a local file",
        "abc123, requires a target node ID",
        "https://example.com/design, Invalid design target"
    )
    fun `rejects a target without a Figma frame`(figmaTarget: String, expectedMessage: String) {
        val result = runFetch(
            listOf(figmaTarget, directory.resolve("out.json").toString()),
            onDownload = { _, _ -> error("An invalid target must prevent the download") }
        )

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains(expectedMessage), result.stderr)
    }

    /**
     * Verifies that a folder as output is a usage error, before anything is downloaded.
     */
    @Test
    fun `rejects a folder as the output path`() {
        val result = runFetch(
            listOf(LINK, directory.toString()),
            onDownload = { _, _ -> error("A folder must prevent the download") }
        )

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("is a folder"), result.stderr)
    }

    /**
     * Verifies that a Figma error, e.g. a missing token, is reported with exit code 2 and no file is written.
     */
    @Test
    fun `reports a Figma error without writing the file`() {
        val output = directory.resolve("profile.json")

        val result = runFetch(listOf(LINK, output.toString()), failure = FigmaApiException.MissingTokenException())

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("error: [Figma Ingestion] Figma API error: Figma API token is missing"), result.stderr)
        assertFalse(Files.exists(output))
    }

    /**
     * Verifies that a file that cannot be written is reported with exit code 2.
     */
    @Test
    fun `reports an output file that cannot be written`() {
        val blocker = directory.resolve("taken")
        Files.writeString(blocker, "a file, not a folder")

        val result = runFetch(listOf(LINK, blocker.resolve("profile.json").toString()))

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("Could not write"), result.stderr)
    }

    private companion object {
        const val LINK = "https://www.figma.com/design/abc123/App?node-id=1-23"
        const val FRAME_RESPONSE = """{"name":"App","nodes":{"1:23":{"document":{"id":"1:23","name":"Profile","type":"FRAME"}}}}"""
    }
}
