package alanna.cli

import alanna.core.ir.LayoutNode
import alanna.core.ir.dump.toAsciiTree
import alanna.core.ir.dump.toCompilerPrefix
import alanna.figma.target.FigmaTarget
import alanna.figma.target.FigmaTargetParser
import alanna.orchestrator.DumpTarget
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
import com.github.ajalt.clikt.parameters.options.optionalValue
import com.github.ajalt.clikt.parameters.options.versionOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path

/**
 * Alanna CLI entrypoint and argument parser (FR-05, FR-11, FR-19, ADR-02, ADR-04).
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

    val dumpIrOption by option(
        "--dump-ir",
        help = "Dump normalized canonical IR trees [all|compose|figma] (FR-19)"
    ).optionalValue("all")

    val jsonOption by option(
        "--json",
        help = "Output in machine-readable JSON format for AI agents (FR-11, FR-19)"
    ).flag(default = false)

    val verboseOption by option(
        "-v", "--verbose",
        help = "Include default zero metrics in ASCII and JSON dumps"
    ).flag(default = false)

    override fun run() {
        val dumpTarget = resolveDumpTarget()

        val resolvedSource = when (dumpTarget) {
            DumpTarget.FIGMA -> resolveSourcePathOrNull()
            DumpTarget.COMPOSE, DumpTarget.ALL, null -> resolveSourcePath()
        }

        val resolvedTarget = when (dumpTarget) {
            DumpTarget.COMPOSE -> resolveFigmaTargetOrNull()
            DumpTarget.FIGMA, DumpTarget.ALL, null -> resolveFigmaTarget()
        }

        val config = ValidationConfig(
            sourcePath = resolvedSource,
            target = resolvedTarget,
            composableName = composableOption,
            refresh = refresh,
            noCache = noCache,
            token = tokenOption,
            dumpTarget = dumpTarget ?: DumpTarget.ALL
        )

        val result = orchestratorFactory().use { orchestrator ->
            orchestrator.execute(config)
        }

        handlePipelineResult(result, dumpTarget)
    }

    private fun resolveDumpTarget(): DumpTarget? {
        val raw = dumpIrOption ?: return null
        return when (raw.trim().lowercase()) {
            "compose" -> DumpTarget.COMPOSE
            "figma" -> DumpTarget.FIGMA
            "all", "" -> DumpTarget.ALL
            else -> throw UsageError("Invalid --dump-ir target '$raw'. Expected 'all', 'compose', or 'figma'.")
        }
    }

    private fun resolveSourcePathOrNull(): Path? {
        val rawSource = sourceOption ?: sourceArg ?: return null
        return Path.of(rawSource)
    }

    private fun resolveSourcePath(): Path {
        return resolveSourcePathOrNull()
            ?: throw UsageError("Missing Kotlin source file. Provide SOURCE argument or --source flag.")
    }

    private fun resolveFigmaTargetOrNull(): FigmaTarget? {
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

        return null
    }

    private fun resolveFigmaTarget(): FigmaTarget {
        return resolveFigmaTargetOrNull()
            ?: throw UsageError("Missing Figma design target. Provide FIGMA_TARGET argument, --url, or --file and --node-id.")
    }

    private inline fun parseTargetOrThrow(contextMessage: String, parseAction: () -> FigmaTarget): FigmaTarget {
        return try {
            parseAction()
        } catch (e: Exception) {
            throw UsageError("$contextMessage: ${e.message}")
        }
    }

    @Serializable
    private data class IrDumpOutput(
        val compose: LayoutNode? = null,
        val figma: LayoutNode? = null
    )

    @Serializable
    private data class JsonStatusOutput(
        val status: String,
        val message: String
    )

    private val jsonSerializer = Json {
        prettyPrint = true
        encodeDefaults = false
    }

    private val verboseJsonSerializer = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private fun handlePipelineResult(result: PipelineResult, dumpTarget: DumpTarget?) {
        val activeSerializer = if (verboseOption) verboseJsonSerializer else jsonSerializer
        when (result) {
            is PipelineResult.Success -> {
                if (dumpTarget != null) {
                    if (jsonOption) {
                        val output = when (dumpTarget) {
                            DumpTarget.COMPOSE -> IrDumpOutput(compose = result.composeIr)
                            DumpTarget.FIGMA -> IrDumpOutput(figma = result.figmaIr)
                            DumpTarget.ALL -> IrDumpOutput(compose = result.composeIr, figma = result.figmaIr)
                        }
                        echo(activeSerializer.encodeToString(output))
                    } else {
                        when (dumpTarget) {
                            DumpTarget.COMPOSE -> {
                                echo("=== Compose Canonical IR ===")
                                echo(result.composeIr?.toAsciiTree(verbose = verboseOption) ?: "<Empty IR>")
                            }
                            DumpTarget.FIGMA -> {
                                echo("=== Figma Canonical IR ===")
                                echo(result.figmaIr?.toAsciiTree(verbose = verboseOption) ?: "<Empty IR>")
                            }
                            DumpTarget.ALL -> {
                                echo("=== Compose Canonical IR ===")
                                echo(result.composeIr?.toAsciiTree(verbose = verboseOption) ?: "<Empty IR>")
                                echo("")
                                echo("=== Figma Canonical IR ===")
                                echo(result.figmaIr?.toAsciiTree(verbose = verboseOption) ?: "<Empty IR>")
                            }
                        }
                    }
                } else if (jsonOption) {
                    echo(activeSerializer.encodeToString(JsonStatusOutput("ok", "Canonical IR generated successfully for both Compose and Figma.")))
                } else {
                    echo("Alanna: Canonical IR generated successfully for both Compose and Figma.") //TODO Will show diff when that gets added
                }
            }

            is PipelineResult.SourceError -> {
                if (jsonOption) {
                    echo(activeSerializer.encodeToString(JsonStatusOutput("error", result.message)), err = true)
                } else {
                    val locPrefix = result.location?.toCompilerPrefix() ?: ""
                    echo("${locPrefix}error: ${result.message}", err = true)
                }
                throw ProgramResult(1)
            }

            is PipelineResult.FigmaError -> {
                if (jsonOption) {
                    echo(activeSerializer.encodeToString(JsonStatusOutput("error", result.message)), err = true)
                } else {
                    echo("error: [Figma Ingestion] ${result.message}", err = true)
                }
                throw ProgramResult(1)
            }

            is PipelineResult.ConfigurationError -> {
                if (jsonOption) {
                    echo(activeSerializer.encodeToString(JsonStatusOutput("error", result.message)), err = true)
                } else {
                    echo("error: [Configuration] ${result.message}", err = true)
                }
                throw ProgramResult(1)
            }
        }
    }
}
