package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import alanna.cli.orchestrator.PipelineFailure
import alanna.figma.api.FigmaApiException
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.target.FigmaTarget
import alanna.figma.target.FigmaTargetParser
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `alanna fetch` command: saves one Figma frame as a local JSON file, e.g.
 * `alanna fetch "https://www.figma.com/design/abc123/App?node-id=1-23" figma/profile.json`.
 *
 * The frame is always fetched live from the Figma API. The response is written unchanged, in the
 * `/nodes` format that `alanna check` reads from a local file. The Figma cache is neither read
 * nor written. Missing folders are created, and an existing file is replaced.
 *
 * @property downloadFrame Fetches the raw `/nodes` response for a frame with an optional token.
 * Tests replace it so no network request is made.
 */
class FetchCommand(
    internal var downloadFrame: (FigmaTarget.Remote, String?) -> String = ::downloadLive
) : AlannaSubcommand(
    name = "fetch"
) {

    /**
     * Returns the one-line description shown in `alanna --help` and `alanna fetch --help`.
     */
    override fun help(context: Context): String =
        "Save a Figma frame as a local JSON file that 'alanna check' can read."

    private val figmaArg by argument(
        name = "FIGMA_TARGET",
        help = "Figma frame URL, or a Figma file key with --node-id"
    )

    private val outputArg by argument(
        name = "OUTPUT",
        help = "Path of the JSON file to write, e.g. figma/profile.json"
    )

    private val figmaOptions by FigmaOptions()

    /**
     * Fetches the frame and writes it to the output file, then prints where it was saved, e.g.
     * `Saved frame 1:23 from file abc123 to figma/profile.json.`
     */
    override fun run() {
        val target = resolveTarget()
        val output = Path.of(outputArg)
        if (Files.isDirectory(output)) {
            usageError("'$outputArg' is a folder. Give the path of the JSON file to write, e.g. figma/profile.json.")
        }

        val json = try {
            downloadFrame(target, figmaOptions.token)
        } catch (e: FigmaApiException) {
            fail(PipelineFailure.FigmaError.fromApiError(e).formatForTerminal(Path.of("")))
        } catch (e: IllegalArgumentException) {
            // FigmaJsonParser reports a response it cannot read with IllegalArgumentException.
            fail(PipelineFailure.FigmaError.fromUnreadableResponse(e).formatForTerminal(Path.of("")))
        }

        val replaced = Files.exists(output)
        try {
            output.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            Files.writeString(output, json, StandardCharsets.UTF_8)
        } catch (e: IOException) {
            fail("error: Could not write '$outputArg': ${e.message}")
        }
        val suffix = if (replaced) " (replaced the existing file)." else "."
        echo("Saved frame ${target.nodeId} from file ${target.fileKey} to $outputArg$suffix")
    }

    /**
     * Reads the Figma frame from the argument and `--node-id`. A local JSON file is a usage error,
     * because there is nothing to fetch.
     */
    private fun resolveTarget(): FigmaTarget.Remote {
        val target = try {
            FigmaTargetParser.parse(figmaArg, figmaOptions.nodeId)
        } catch (e: IllegalArgumentException) {
            // FigmaTargetParser reports an invalid URL or file key with IllegalArgumentException.
            usageError("Invalid Figma target '$figmaArg': ${e.message}")
        }
        return when (target) {
            is FigmaTarget.Remote -> target
            is FigmaTarget.LocalFile ->
                usageError("'$figmaArg' is a local file. alanna fetch needs a Figma URL, or a file key with --node-id.")
        }
    }

    /**
     * Prints [message], e.g. `error: Could not write 'figma/profile.json': Access is denied`, on
     * stderr and ends with exit code 2.
     */
    private fun fail(message: String): Nothing {
        echo(message, err = true)
        throw ProgramResult(EXIT_CODE_FATAL_ERROR)
    }

    private companion object {
        /**
         * Fetches the frame from the Figma API with a client that has no disk cache, so the
         * user's cache folder is not created or changed.
         */
        fun downloadLive(target: FigmaTarget.Remote, token: String?): String =
            FigmaIngestionService(
                restClient = FigmaRestClient.create(),
                diskCache = InMemoryFigmaCache()
            ).use { service ->
                runBlocking { service.downloadNodeJson(target, token) }
            }
    }
}
