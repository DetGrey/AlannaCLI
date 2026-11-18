package alanna.cli

import alanna.figma.target.FigmaTarget
import alanna.figma.target.FigmaTargetParser
import alanna.orchestrator.PipelineOrchestrator
import alanna.orchestrator.PipelineResult
import alanna.orchestrator.ValidationConfig
import alanna.orchestrator.ValidationPipelineOrchestrator
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.versionOption
import java.nio.file.Path

/**
 * Alanna CLI entrypoint and argument parser (FR-05, ADR-02, ADR-04).
 *
 * Implements a flexible hybrid parameter interface accepting both positional arguments
 * and explicit named flags for Compose source files and Figma targets.
 *
 * Exits with status code 0 on successful canonical IR generation, or status code 1 on Fail-Fast errors.
 */
class AlannaCommand(
    private val orchestratorFactory: () -> PipelineOrchestrator = { ValidationPipelineOrchestrator() }
) : CliktCommand(
    name = "alanna"
) {

    init {
        versionOption(AlannaVersion.CURRENT)
    }

    // Positional arguments
    val sourceArg by argument(
        name = "SOURCE",
        help = "Path to the Kotlin source file containing the target Composable"
    ).optional()

    val figmaArg by argument(
        name = "FIGMA_TARGET",
        help = "Figma browser URL, file key, or local JSON test file"
    ).optional()

    // Named options
    val sourceOption by option(
        "-s", "--source",
        help = "Path to the Kotlin source file"
    )

    val urlOption by option(
        "-u", "--url",
        help = "Direct Figma browser URL"
    )

    val fileOption by option(
        "-f", "--file",
        help = "Figma file key or local JSON file path"
    )

    val nodeIdOption by option(
        "-n", "--node-id",
        help = "Target Figma node ID (e.g. '1:65' or '1-65')"
    )

    val composableOption by option(
        "-c", "--composable",
        help = "Explicit target @Composable function name override"
    )

    val refresh by option(
        "--refresh",
        help = "Bypass local cache and force live fetch from Figma API"
    ).flag(default = false)

    val noCache by option(
        "--no-cache",
        help = "Enforce ephemeral zero-disk caching (RAM-only mode)"
    ).flag(default = false)

    val tokenOption by option(
        "-t", "--token",
        help = "Figma API access token (overrides FIGMA_TOKEN environment variable)"
    )

    override fun run() {
        val resolvedSource = resolveSourcePath()
        val resolvedTarget = resolveFigmaTarget()

        val config = ValidationConfig(
            sourcePath = resolvedSource,
            target = resolvedTarget,
            composableName = composableOption,
            refresh = refresh,
            noCache = noCache,
            token = tokenOption
        )

        val result = orchestratorFactory().use { orchestrator ->
            orchestrator.execute(config)
        }

        handlePipelineResult(result)
    }

    private fun resolveSourcePath(): Path {
        val rawSource = sourceOption ?: sourceArg
            ?: throw UsageError("Missing Kotlin source file. Provide SOURCE argument or --source flag.")
        return Path.of(rawSource)
    }

    private fun resolveFigmaTarget(): FigmaTarget {
        urlOption?.takeIf { it.isNotBlank() }?.let { url ->
            return parseTargetOrThrow("Invalid Figma URL") { FigmaTargetParser.parseUrl(url) }
        }

        fileOption?.takeIf { it.isNotBlank() }?.let { file ->
            return parseTargetOrThrow("Invalid Figma target from --file") {
                FigmaTargetParser.parse(file, nodeIdOption)
            }
        }

        figmaArg?.takeIf { it.isNotBlank() }?.let { arg ->
            return parseTargetOrThrow("Invalid Figma target '$arg'") {
                FigmaTargetParser.parse(arg, nodeIdOption)
            }
        }

        throw UsageError("Missing Figma design target. Provide FIGMA_TARGET argument, --url, or --file and --node-id.")
    }

    private inline fun parseTargetOrThrow(contextMessage: String, parseAction: () -> FigmaTarget): FigmaTarget {
        return try {
            parseAction()
        } catch (e: Exception) {
            throw UsageError("$contextMessage: ${e.message}")
        }
    }

    private fun handlePipelineResult(result: PipelineResult) {
        when (result) {
            is PipelineResult.Success -> {
                echo("Alanna: Canonical IR generated successfully for both Compose and Figma.")
            }

            is PipelineResult.SourceError -> {
                val locPrefix = result.location?.let { "${it.file}:${it.line}:${it.column}: " } ?: ""
                echo("${locPrefix}error: ${result.message}", err = true)
                throw ProgramResult(1)
            }

            is PipelineResult.FigmaError -> {
                echo("error: [Figma Ingestion] ${result.message}", err = true)
                throw ProgramResult(1)
            }

            is PipelineResult.ConfigurationError -> {
                echo("error: [Configuration] ${result.message}", err = true)
                throw ProgramResult(1)
            }
        }
    }
}
