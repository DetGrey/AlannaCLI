package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import alanna.cli.orchestrator.PipelineFailure
import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import alanna.figma.api.FigmaApiException
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.target.FigmaTarget
import alanna.penpot.api.PenpotApiException
import alanna.penpot.api.PenpotIngestionService
import alanna.penpot.api.PenpotRestClient
import alanna.penpot.cache.InMemoryPenpotCache
import alanna.penpot.target.PenpotTarget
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
 * The `alanna fetch` command: saves one remote Figma frame or Penpot board as a local JSON file, e.g.
 * `alanna fetch "https://www.figma.com/design/abc123/App?node-id=1-23" figma/profile.json` or
 * `alanna fetch "https://design.penpot.app/?screen=workspace&file-id=...&page-id=...&board-id=..." penpot/login.json`.
 *
 * The design is always fetched live from the remote API without reading or writing the disk cache.
 *
 * @property downloadFigmaFrame Fetches the raw `/nodes` response for a Figma frame. Tests replace it.
 * @property downloadPenpotBoard Fetches the compact board subtree JSON for a Penpot board. Tests replace it.
 */
class FetchCommand(
    internal var downloadFigmaFrame: (FigmaTarget.Remote, String?) -> String = ::downloadFigmaLive,
    internal var downloadPenpotBoard: (PenpotTarget.Remote, String?) -> String = ::downloadPenpotLive
) : AlannaSubcommand(
    name = "fetch"
) {

    /**
     * Returns the one-line description shown in `alanna --help` and `alanna fetch --help`.
     */
    override fun help(context: Context): String =
        "Save a Figma frame or Penpot board as a local JSON file that 'alanna check' can read."

    private val figmaArg by argument(
        name = "DESIGN_TARGET",
        help = "Figma frame URL, Penpot workspace URL, or a Figma file key with --node-id"
    )

    private val outputArg by argument(
        name = "OUTPUT",
        help = "Path of the JSON file to write, e.g. figma/profile.json"
    )

    private val figmaOptions by FigmaOptions()

    /**
     * Fetches the design and writes it to the output file, then prints where it was saved.
     */
    override fun run() {
        val target = resolveTarget()
        val output = Path.of(outputArg)
        if (Files.isDirectory(output)) {
            usageError("'$outputArg' is a folder. Give the path of the JSON file to write, e.g. figma/profile.json.")
        }

        val json = fetchLiveJson(target)
        val replaced = Files.exists(output)
        writeOutput(output, json)
        val suffix = if (replaced) " (replaced the existing file)." else "."
        echo(formatSavedMessage(target, suffix))
    }

    private fun fetchLiveJson(target: DesignTarget): String = when (target) {
        is FigmaTarget.Remote -> fetchFigmaJson(target)
        is PenpotTarget.Remote -> fetchPenpotJson(target)
        else -> usageError("'$figmaArg' is a local file. alanna fetch needs a remote design URL or Figma file key.")
    }

    private fun fetchFigmaJson(target: FigmaTarget.Remote): String = try {
        downloadFigmaFrame(target, figmaOptions.token)
    } catch (e: FigmaApiException) {
        fail(PipelineFailure.FigmaError.fromApiError(e).formatForTerminal(Path.of("")))
    } catch (e: IllegalArgumentException) {
        fail(PipelineFailure.FigmaError.fromUnreadableResponse(e).formatForTerminal(Path.of("")))
    }

    private fun fetchPenpotJson(target: PenpotTarget.Remote): String = try {
        downloadPenpotBoard(target, figmaOptions.token)
    } catch (e: PenpotApiException) {
        fail(PipelineFailure.DesignError.fromApiError(DesignProviderId.PENPOT, e).formatForTerminal(Path.of("")))
    } catch (e: IllegalArgumentException) {
        fail(PipelineFailure.DesignError.fromUnreadableResponse(DesignProviderId.PENPOT, e).formatForTerminal(Path.of("")))
    }

    private fun writeOutput(output: Path, json: String) {
        try {
            output.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            Files.writeString(output, json, StandardCharsets.UTF_8)
        } catch (e: IOException) {
            fail("error: Could not write '$outputArg': ${e.message}")
        }
    }

    private fun formatSavedMessage(target: DesignTarget, suffix: String): String = when (target) {
        is FigmaTarget.Remote -> "Saved frame ${target.nodeId} from file ${target.fileKey} to $outputArg$suffix"
        is PenpotTarget.Remote -> {
            val boardLabel = target.boardId ?: "root"
            "Saved Penpot board $boardLabel from file ${target.fileId} to $outputArg$suffix"
        }
        else -> "Saved design to $outputArg$suffix"
    }

    /**
     * Reads the remote design target from the argument and `--node-id`. A local JSON file is a usage error.
     */
    private fun resolveTarget(): DesignTarget {
        val target = try {
            DesignTargetResolver.parse(figmaArg, figmaOptions.nodeId)
        } catch (e: IllegalArgumentException) {
            usageError("Invalid design target '$figmaArg': ${e.message}")
        }
        if (target.localPath != null) {
            usageError("'$figmaArg' is a local file. alanna fetch needs a Figma or Penpot URL, or a Figma file key with --node-id.")
        }
        return target
    }

    private fun fail(message: String): Nothing {
        echo(message, err = true)
        throw ProgramResult(EXIT_CODE_FATAL_ERROR)
    }

    private companion object {
        fun downloadFigmaLive(target: FigmaTarget.Remote, token: String?): String =
            FigmaIngestionService(
                restClient = FigmaRestClient.create(),
                diskCache = InMemoryFigmaCache()
            ).use { service ->
                runBlocking { service.downloadNodeJson(target, token) }
            }

        fun downloadPenpotLive(target: PenpotTarget.Remote, token: String?): String =
            PenpotIngestionService(
                restClient = PenpotRestClient.create(),
                diskCache = InMemoryPenpotCache()
            ).use { service ->
                runBlocking { service.downloadBoardJson(target, token) }
            }
    }
}
