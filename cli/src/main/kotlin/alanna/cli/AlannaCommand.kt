package alanna.cli

import alanna.cli.AlannaCommand.Companion.EXIT_CODE_FATAL_ERROR
import alanna.cli.AlannaCommand.Companion.EXIT_CODE_OK
import alanna.cli.AlannaCommand.Companion.EXIT_CODE_VALIDATION_ERROR
import alanna.cli.orchestrator.DumpIrRequest
import alanna.cli.orchestrator.DumpIrResult
import alanna.cli.orchestrator.DumpTarget
import alanna.cli.orchestrator.IngestionOptions
import alanna.cli.orchestrator.PipelineFailure
import alanna.cli.orchestrator.PipelineOrchestrator
import alanna.cli.orchestrator.ValidateRequest
import alanna.cli.orchestrator.ValidationPipelineOrchestrator
import alanna.cli.orchestrator.ValidationResult
import alanna.cli.profiler.PipelineProfile
import alanna.cli.profiler.ProfileTableFormatter
import alanna.cli.update.PendingUpdateCheck
import alanna.cli.update.UpdateCheckResult
import alanna.cli.update.UpdateNotifier
import alanna.cli.watch.WatchRunner
import alanna.cli.watch.WatchSessionConfig
import alanna.core.ir.LayoutNode
import alanna.core.ir.dump.toAsciiTree
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.DiffReport
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.report.ReportFormat
import alanna.diff.report.ReporterConfig
import alanna.diff.report.ReporterFactory
import alanna.figma.cache.DiskFigmaCache
import alanna.figma.target.FigmaTarget
import alanna.figma.target.FigmaTargetParser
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
 * Alanna CLI entrypoint and argument parser (FR-05, FR-08, FR-10, FR-11, FR-19, ADR-02, ADR-04).
 *
 * Implements a hybrid parameter interface accepting both positional arguments and explicit named
 * flags for Compose source files, Figma targets, diff tolerances, and dual-mode reporting.
 *
 * Uses standard compiler exit codes:
 * - [EXIT_CODE_OK] (`0`): Conforming layout, warnings-only without `--fail-on-warning`, or IR dump success.
 * - [EXIT_CODE_VALIDATION_ERROR] (`1`): One or more layout validation errors (or warnings when `--fail-on-warning` is set).
 * - [EXIT_CODE_FATAL_ERROR] (`2`): Fatal system, syntax, Figma ingestion, configuration, or CLI usage error.
 *
 * @property orchestratorFactory Factory creating a fresh [PipelineOrchestrator] per invocation.
 * @property baseDir Base directory used by reporters to relativize clickable source paths.
 * @property ansiEnabled Default ANSI color preference (respects `NO_COLOR` when not overridden).
 * @property nanoTimeProvider Monotonic clock source used to measure diagnostic reporting when `--profile` is enabled.
 */
class AlannaCommand(
    private val orchestratorFactory: () -> PipelineOrchestrator = { ValidationPipelineOrchestrator() },
    private val baseDir: Path = Path.of("").toAbsolutePath(),
    private val ansiEnabled: Boolean = System.getenv("NO_COLOR").isNullOrEmpty(),
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    private val watchOrchestratorFactory: () -> PipelineOrchestrator = {
        ValidationPipelineOrchestrator(enableInMemoryCache = true)
    },
    private val watchRunnerStarter: ((WatchSessionConfig, PipelineOrchestrator, (String) -> Unit, (String) -> Unit) -> Unit)? = null
) : CliktCommand(
    name = "alanna"
) {

    private val updateNotifier = UpdateNotifier()

    /**
     * Starts an independent update check for eligible terminal runs.
     */
    internal var startUpdateCheck: (publishForWatch: ((String) -> Unit)?) -> PendingUpdateCheck? = updateNotifier::start

    /**
     * Reads the published version when the user explicitly requests a check.
     */
    internal var checkForUpdates: () -> UpdateCheckResult? = updateNotifier::checkNow

    /**
     * Deletes the cached Figma responses in [CacheScope] and returns how many files were deleted and
     * from which folder.
     */
    internal var clearFigmaCache: (CacheScope) -> Pair<Int, Path> = { scope ->
        val cache = DiskFigmaCache()
        val deleted = when (scope) {
            CacheScope.All -> cache.deleteAll()
            is CacheScope.FigmaFile -> cache.deleteFile(scope.fileKey)
            is CacheScope.Frame -> cache.delete(scope.fileKey, scope.nodeId)
        }
        deleted to cache.cacheDir
    }

    /**
     * The cached Figma responses that `--clear-cache` deletes.
     */
    sealed interface CacheScope {
        /** Every cached response (`--clear-cache=all`). */
        data object All : CacheScope

        /** Every frame of one Figma file, from a link without `node-id`. */
        data class FigmaFile(val fileKey: String) : CacheScope

        /** One frame, from a link with `node-id`. */
        data class Frame(val fileKey: String, val nodeId: String) : CacheScope
    }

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

    val toleranceOption by option(
        "--tolerance",
        help = "Maximum allowed dp delta for spacing, padding, sizing, and corner radius checks (default 0.9)"
    )

    val formatOption by option(
        "--format",
        help = "Output format [terminal|json]"
    )

    val failOnWarningOption by option(
        "--fail-on-warning",
        help = "Exit with status code 1 when warnings are reported"
    ).flag(default = false)

    val noColorOption by option(
        "--no-color",
        help = "Disable ANSI color codes in terminal output"
    ).flag(default = false)

    val dumpIrOption by option(
        "--dump-ir",
        help = "Dump normalized canonical IR trees [all|compose|figma]"
    ).optionalValue("all")

    val jsonOption by option(
        "--json",
        help = "Output in machine-readable JSON format for AI agents (shorthand for --format json)"
    ).flag(default = false)

    val verboseOption by option(
        "-v", "--verbose",
        help = "Include default zero metrics in IR dumps, list values that were not compared, and pretty-print JSON diagnostics"
    ).flag(default = false)

    val profileOption by option(
        "--profile",
        help = "Measure and print a per-phase millisecond benchmark table to stderr"
    ).flag(default = false)

    val watchOption by option(
        "--watch",
        help = "Watch source files for changes and revalidate on save with 150 ms debouncing"
    ).flag(default = false)

    private val checkForUpdatesOption by option(
        "--check-for-updates",
        help = "Check the published Alanna package version and report the result"
    ).flag(default = false)

    private val clearCacheOption by option(
        "--clear-cache",
        help = "Delete cached Figma responses and exit: a Figma URL deletes that frame, or the whole file without node-id; 'all' deletes everything"
    ).optionalValue("")

    /**
     * Parses CLI options, dispatches IR inspection (`--dump-ir`), persistent watching (`--watch`),
     * or single-shot conformance validation, and maps outcomes to standard compiler exit codes.
     */
    override fun run() {
        when (val action = resolveCommandAction()) {
            CommandAction.CheckForUpdates -> executeUpdateCheck()
            is CommandAction.ClearCache -> executeClearCache(action.scope)
            is CommandAction.DumpIr -> runWithUpdateNotice(action.format) { executeDumpIr(action) }
            is CommandAction.Watch -> executeWatch(action)
            is CommandAction.Validate -> runWithUpdateNotice(action.format) { executeValidation(action) }
        }
    }

    /**
     * Prints the explicit check result or reports that the published version could not be verified.
     */
    private fun executeUpdateCheck() {
        val result = checkForUpdates()
        if (result == null) {
            echo("Could not check the published Alanna version on GitHub.", err = true)
            throw ProgramResult(EXIT_CODE_FATAL_ERROR)
        }
        echo(result.message)
    }

    /**
     * Deletes the cached Figma responses in [scope] and prints how many were deleted, e.g.
     * `Deleted 1 cached Figma response for frame 108:559 in file abc123 from C:\Users\me\AppData\Local\alanna\cache.`
     */
    private fun executeClearCache(scope: CacheScope) {
        val (deleted, directory) = clearFigmaCache(scope)
        val noun = if (deleted == 1) "response" else "responses"
        val target = when (scope) {
            CacheScope.All -> ""
            is CacheScope.FigmaFile -> " for file ${scope.fileKey}"
            is CacheScope.Frame -> " for frame ${scope.nodeId} in file ${scope.fileKey}"
        }
        echo("Deleted $deleted cached Figma $noun$target from $directory.")
    }

    /**
     * Reads the value of `--clear-cache`: `all`, or a Figma URL with or without `node-id`.
     * A missing value or a local file is a usage error, because only Figma API responses are cached.
     */
    private fun resolveCacheScope(value: String): CacheScope {
        val trimmed = value.trim()
        if (trimmed.equals("all", ignoreCase = true)) return CacheScope.All
        if (trimmed.isEmpty()) {
            usageError("--clear-cache needs a value: a Figma URL to delete that frame or file, or 'all' to delete every cached response.")
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            usageError("--clear-cache takes a Figma URL or 'all'. Local Figma JSON files are not cached.")
        }
        val link = try {
            FigmaTargetParser.parseLink(trimmed)
        } catch (error: IllegalArgumentException) {
            usageError(error.message ?: "Invalid Figma URL: '$trimmed'.")
        }
        val nodeId = link.nodeId ?: return CacheScope.FigmaFile(link.fileKey)
        return CacheScope.Frame(link.fileKey, nodeId)
    }

    /**
     * Runs a one-shot command and prints any ready notice after the command output.
     */
    private fun runWithUpdateNotice(format: ReportFormat, execute: () -> Unit) {
        startTerminalUpdateCheck(format).use { check ->
            try {
                execute()
            } finally {
                check?.awaitNotice()?.let { echo(it, err = true) }
            }
        }
    }

    /**
     * Starts the optional notice for terminal output with caching enabled.
     */
    private fun startTerminalUpdateCheck(
        format: ReportFormat,
        publishForWatch: ((String) -> Unit)? = null
    ): PendingUpdateCheck? {
        if (format != ReportFormat.TERMINAL || noCache) return null
        return startUpdateCheck(publishForWatch)
    }

    /**
     * Resolves CLI flags and positional arguments into an explicit, mutually exclusive [CommandAction].
     */
    private fun resolveCommandAction(): CommandAction {
        clearCacheOption?.let { value ->
            if (checkForUpdatesOption || watchOption || dumpIrOption != null || resolveReportFormat() != ReportFormat.TERMINAL ||
                sourceArg != null || sourceOption != null || figmaArg != null || fileOption != null ||
                urlOption != null || nodeIdOption != null
            ) {
                usageError("Use --clear-cache without validation inputs, --watch, --dump-ir, --check-for-updates, or JSON output.")
            }
            return CommandAction.ClearCache(resolveCacheScope(value))
        }
        if (checkForUpdatesOption) {
            if (watchOption || dumpIrOption != null || resolveReportFormat() != ReportFormat.TERMINAL ||
                sourceArg != null || sourceOption != null || figmaArg != null || fileOption != null ||
                urlOption != null || nodeIdOption != null
            ) {
                usageError("Use --check-for-updates without validation inputs, --watch, --dump-ir, or JSON output.")
            }
            return CommandAction.CheckForUpdates
        }
        val dumpTarget = resolveDumpTarget()
        val reportFormat = resolveReportFormat()
        val options = IngestionOptions(
            composableName = composableOption,
            refresh = refresh,
            noCache = noCache,
            token = tokenOption,
            profile = profileOption
        )

        if (dumpTarget != null) {
            if (watchOption) {
                usageError("Cannot combine --watch with --dump-ir.")
            }
            if (toleranceOption != null || failOnWarningOption) {
                usageError("Cannot combine --dump-ir with --tolerance or --fail-on-warning.")
            }
            val request = DumpIrRequest(
                dumpTarget = dumpTarget,
                sourcePath = if (dumpTarget.includesCompose) resolveSourcePath() else resolveSourcePathOrNull(),
                target = if (dumpTarget.includesFigma) resolveFigmaTarget() else resolveFigmaTargetOrNull(),
                options = options
            )
            return CommandAction.DumpIr(request = request, format = reportFormat)
        }

        if (watchOption && failOnWarningOption) {
            usageError("Cannot combine --watch with --fail-on-warning.")
        }

        val request = ValidateRequest(
            sourcePath = resolveSourcePath(),
            target = resolveFigmaTarget(),
            toleranceDp = resolveTolerance(),
            options = options
        )
        if (watchOption) {
            return CommandAction.Watch(request = request, format = reportFormat)
        }
        return CommandAction.Validate(request = request, format = reportFormat)
    }

    /**
     * Executes persistent on-save file watching with in-memory caching and debouncing (FR-14).
     */
    private fun executeWatch(action: CommandAction.Watch) {
        val watchConfig = WatchSessionConfig(
            request = action.request,
            format = action.format,
            baseDir = baseDir,
            ansiEnabled = ansiEnabled && !noColorOption,
            prettyPrintJson = verboseOption,
            listNotCompared = verboseOption
        )
        watchOrchestratorFactory().use { orchestrator ->
            val customStarter = watchRunnerStarter
            if (customStarter != null) {
                customStarter(watchConfig, orchestrator, { echo(it) }, { echo(it, err = true) })
                return
            }

            WatchRunner(
                config = watchConfig,
                orchestrator = orchestrator,
                out = { echo(it) },
                err = { echo(it, err = true) },
                nanoTimeProvider = nanoTimeProvider
            ).use { runner ->
                val shutdownHook = Thread({ runner.stop() }, "AlannaWatchShutdown")
                Runtime.getRuntime().addShutdownHook(shutdownHook)
                try {
                    startTerminalUpdateCheck(action.format, runner::showUpdateNotice).use {
                        runner.start()
                    }
                } finally {
                    runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
                }
            }
        }
    }

    /**
     * Executes the selective IR-inspection action and renders the extracted trees.
     */
    private fun executeDumpIr(action: CommandAction.DumpIr) {
        val result = orchestratorFactory().use { orchestrator ->
            orchestrator.dumpIr(action.request)
        }
        handleDumpResult(result, action.format)
    }

    /**
     * Executes full conformance validation and formats the resulting diagnostics.
     */
    private fun executeValidation(action: CommandAction.Validate) {
        val result = orchestratorFactory().use { orchestrator ->
            orchestrator.validate(action.request)
        }
        handleValidationResult(result, action.format)
    }

    private fun resolveDumpTarget(): DumpTarget? {
        val raw = dumpIrOption ?: return null
        return DumpTarget.fromRawOrNull(raw)
            ?: usageError("Invalid --dump-ir target '$raw'. Expected 'all', 'compose', or 'figma'.")
    }

    /**
     * Resolves the output format from `--format` and `--json`, and rejects combinations that disagree.
     */
    private fun resolveReportFormat(): ReportFormat {
        val rawFormat = formatOption
        if (rawFormat != null) {
            val parsed = try {
                ReportFormat.fromCliName(rawFormat)
            } catch (e: IllegalArgumentException) {
                usageError(e.message ?: "Invalid --format value '$rawFormat'.")
            }

            if (jsonOption && parsed != ReportFormat.JSON) {
                usageError("Cannot combine --json with --format ${parsed.cliName}.")
            }
            return parsed
        }
        return if (jsonOption) ReportFormat.JSON else ReportFormat.TERMINAL
    }

    private fun resolveTolerance(): Float {
        val raw = toleranceOption ?: return ValidationContext.DEFAULT_TOLERANCE_DP
        val parsed = raw.trim().toFloatOrNull()
        if (parsed == null || !parsed.isFinite() || parsed < 0f) {
            usageError("Invalid --tolerance '$raw'. Expected a finite non-negative number in dp.")
        }
        return parsed
    }

    private fun resolveSourcePathOrNull(): Path? {
        val rawSource = sourceOption ?: sourceArg ?: return null
        return Path.of(rawSource)
    }

    private fun resolveSourcePath(): Path {
        return resolveSourcePathOrNull()
            ?: usageError("Missing Kotlin source file. Provide SOURCE argument or --source flag.")
    }

    /**
     * Resolves the Figma target from `--url`, `--file` with `--node-id`, or the positional
     * argument, in that order. Returns null when none is given.
     */
    private fun resolveFigmaTargetOrNull(): FigmaTarget? {
        val url = urlOption
        if (!url.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid Figma URL") { FigmaTargetParser.parseUrl(url) }
        }

        val file = fileOption
        if (!file.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid Figma target from --file") {
                FigmaTargetParser.parse(file, nodeIdOption)
            }
        }

        val arg = figmaArg
        if (!arg.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid Figma target '$arg'") {
                FigmaTargetParser.parse(arg, nodeIdOption)
            }
        }

        return null
    }

    private fun resolveFigmaTarget(): FigmaTarget {
        return resolveFigmaTargetOrNull()
            ?: usageError("Missing Figma design target. Provide FIGMA_TARGET argument, --url, or --file and --node-id.")
    }

    private inline fun parseTargetOrThrow(contextMessage: String, parseAction: () -> FigmaTarget): FigmaTarget {
        return try {
            parseAction()
        } catch (e: IllegalArgumentException) {
            // FigmaTargetParser reports an invalid URL or file target with IllegalArgumentException.
            usageError("$contextMessage: ${e.message}")
        }
    }

    private fun usageError(message: String): Nothing =
        throw UsageError(message = message, statusCode = EXIT_CODE_FATAL_ERROR)

    /**
     * The single action a parsed command line asks for.
     */
    private sealed interface CommandAction {
        /**
         * Checks for a newer Alanna release without running a validation.
         */
        data object CheckForUpdates : CommandAction
        /**
         * Deletes the cached Figma responses in [scope] without running a validation (`--clear-cache`).
         */
        data class ClearCache(val scope: CacheScope) : CommandAction
        /**
         * Prints the extracted IR tree(s) without comparing them (`--dump-ir`).
         */
        data class DumpIr(val request: DumpIrRequest, val format: ReportFormat) : CommandAction
        /**
         * Validates once and again on every source change (`--watch`).
         */
        data class Watch(val request: ValidateRequest, val format: ReportFormat) : CommandAction
        /**
         * Runs one validation of the Compose source against the Figma design.
         */
        data class Validate(val request: ValidateRequest, val format: ReportFormat) : CommandAction
    }

    /**
     * JSON shape of `--dump-ir --json`, holding the Compose and/or Figma IR tree.
     */
    @Serializable
    private data class IrDumpOutput(
        val compose: LayoutNode? = null,
        val figma: LayoutNode? = null
    )

    /**
     * JSON shape of a status line, such as a pipeline error, printed with `--json`.
     */
    @Serializable
    private data class JsonStatusOutput(
        val status: String,
        val message: String
    )

    /**
     * Prints the diagnostics or the pipeline error in [reportFormat] and ends with the matching exit code.
     */
    private fun handleValidationResult(result: ValidationResult, reportFormat: ReportFormat) {
        when (result) {
            is ValidationResult.Success -> {
                val reportStart = nanoTimeProvider()
                val reporterConfig = when (reportFormat) {
                    ReportFormat.TERMINAL -> ReporterConfig.Terminal(
                        baseDir = baseDir,
                        ansiEnabled = ansiEnabled && !noColorOption,
                        listNotCompared = verboseOption
                    )
                    ReportFormat.JSON -> ReporterConfig.Json(
                        baseDir = baseDir,
                        prettyPrint = verboseOption,
                        listNotCompared = verboseOption
                    )
                }
                val formatted = ReporterFactory.create(reporterConfig)
                    .format(DiffReport(result.diagnostics, result.notCompared))
                val reportingNanos = (nanoTimeProvider() - reportStart).coerceAtLeast(0L)
                echo(formatted)
                emitProfileIfEnabled(result.profile, reportingNanos)

                val exitCode = resolveValidationExitCode(result.diagnostics, failOnWarningOption)
                if (exitCode != EXIT_CODE_OK) {
                    throw ProgramResult(exitCode)
                }
            }

            is PipelineFailure -> handleFailure(result, reportFormat)
        }
    }

    /**
     * Prints the extracted IR as JSON or an ASCII tree, or the pipeline error, and ends with
     * the matching exit code.
     */
    private fun handleDumpResult(result: DumpIrResult, reportFormat: ReportFormat) {
        when (result) {
            is DumpIrResult.Success -> {
                val reportStart = nanoTimeProvider()
                val rendered = when (reportFormat) {
                    ReportFormat.JSON -> {
                        val activeSerializer = if (verboseOption) VERBOSE_JSON else JSON
                        val output = when (result.target) {
                            DumpTarget.COMPOSE -> IrDumpOutput(compose = result.composeIr)
                            DumpTarget.FIGMA -> IrDumpOutput(figma = result.figmaIr)
                            DumpTarget.ALL -> IrDumpOutput(compose = result.composeIr, figma = result.figmaIr)
                        }
                        activeSerializer.encodeToString(output)
                    }
                    ReportFormat.TERMINAL -> formatAsciiDump(result)
                }
                val reportingNanos = (nanoTimeProvider() - reportStart).coerceAtLeast(0L)
                echo(rendered)
                emitProfileIfEnabled(result.profile, reportingNanos)
            }

            is PipelineFailure -> handleFailure(result, reportFormat)
        }
    }

    private fun emitProfileIfEnabled(profile: PipelineProfile?, reportingNanos: Long) {
        if (profile == null) {
            return
        }
        echo("", err = true)
        echo(ProfileTableFormatter.formatWithReporting(profile, reportingNanos), err = true)
    }

    private fun handleFailure(failure: PipelineFailure, reportFormat: ReportFormat): Nothing {
        when (reportFormat) {
            ReportFormat.JSON -> {
                val activeSerializer = if (verboseOption) VERBOSE_JSON else JSON
                echo(activeSerializer.encodeToString(JsonStatusOutput("error", failure.message)), err = true)
            }
            ReportFormat.TERMINAL -> echo(failure.formatForTerminal(baseDir), err = true)
        }
        throw ProgramResult(EXIT_CODE_FATAL_ERROR)
    }

    /**
     * Returns the validation error exit code when there is an error, or a warning with
     * `--fail-on-warning`, and success otherwise.
     */
    private fun resolveValidationExitCode(
        diagnostics: List<LayoutDiagnostic>,
        failOnWarning: Boolean
    ): Int {
        val hasError = diagnostics.any { it.severity == DiagnosticSeverity.ERROR }
        if (hasError) {
            return EXIT_CODE_VALIDATION_ERROR
        }
        if (failOnWarning && diagnostics.any { it.severity == DiagnosticSeverity.WARNING }) {
            return EXIT_CODE_VALIDATION_ERROR
        }
        return EXIT_CODE_OK
    }

    /**
     * Formats the Compose and/or Figma IR as ASCII trees under a heading each, coloured unless
     * `--no-color` or `NO_COLOR` is set.
     */
    private fun formatAsciiDump(result: DumpIrResult.Success): String = buildString {
        val colors = ansiEnabled && !noColorOption
        if (result.target.includesCompose) {
            appendLine("=== Compose Canonical IR ===")
            append(result.composeIr?.toAsciiTree(verbose = verboseOption, ansiEnabled = colors) ?: "<Empty IR>")
            if (result.target == DumpTarget.ALL) {
                append("\n\n")
            }
        }
        if (result.target.includesFigma) {
            appendLine("=== Figma Canonical IR ===")
            append(result.figmaIr?.toAsciiTree(verbose = verboseOption, ansiEnabled = colors) ?: "<Empty IR>")
        }
    }

    companion object {
        /** Exit code indicating conforming validation, non-blocking warnings only, or a successful IR dump. */
        const val EXIT_CODE_OK: Int = 0

        /** Exit code indicating one or more layout validation errors (or warnings with `--fail-on-warning`). */
        const val EXIT_CODE_VALIDATION_ERROR: Int = 1

        /** Exit code indicating a fatal system, syntax, Figma ingestion, configuration, or CLI usage error. */
        const val EXIT_CODE_FATAL_ERROR: Int = 2

        private val JSON = Json {
            prettyPrint = true
            encodeDefaults = false
        }

        private val VERBOSE_JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }
    }
}
