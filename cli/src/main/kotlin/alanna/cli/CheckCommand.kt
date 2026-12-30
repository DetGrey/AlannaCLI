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
import alanna.cli.orchestrator.toReportInfo
import alanna.cli.profiler.PipelineProfile
import alanna.cli.profiler.ProfileTableFormatter
import alanna.cli.update.PendingUpdateCheck
import alanna.cli.update.UpdateNotifier
import alanna.cli.watch.WatchRunner
import alanna.cli.watch.WatchSessionConfig
import alanna.compose.parser.material3.Material3Version
import alanna.core.ir.LayoutNode
import alanna.core.ir.dump.toAsciiTree
import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import alanna.diff.report.ReportFormat
import alanna.diff.report.ReporterConfig
import alanna.diff.report.ReporterFactory
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.ValidationContext
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.optionalValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path

/**
 * The `alanna check` command: compares a Compose screen with its Figma design
 * (FR-05, FR-08, FR-10, FR-11, FR-19, ADR-02, ADR-04).
 *
 * Accepts both positional arguments and explicit named flags for Compose source files,
 * Figma targets, diff tolerances, and dual-mode reporting, e.g.
 * `alanna check app/src/ProfileScreen.kt figma/profile.json --json`.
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
class CheckCommand(
    private val orchestratorFactory: () -> PipelineOrchestrator = { ValidationPipelineOrchestrator() },
    private val baseDir: Path = Path.of("").toAbsolutePath(),
    private val ansiEnabled: Boolean = System.getenv("NO_COLOR").isNullOrEmpty(),
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    private val watchOrchestratorFactory: () -> PipelineOrchestrator = {
        ValidationPipelineOrchestrator(enableInMemoryCache = true)
    },
    private val watchRunnerStarter: ((WatchSessionConfig, PipelineOrchestrator, (String) -> Unit, (String) -> Unit) -> Unit)? = null
) : AlannaSubcommand(
    name = "check"
) {

    /**
     * Returns the one-line description shown in `alanna --help` and `alanna check --help`.
     */
    override fun help(context: Context): String =
        "Compare a Compose screen with its design and list the differences."

    private val updateNotifier = UpdateNotifier()

    /**
     * Starts an independent update check for eligible terminal runs.
     */
    internal var startUpdateCheck: (publishForWatch: ((String) -> Unit)?) -> PendingUpdateCheck? = updateNotifier::start

    // Positional arguments
    val sourceArg by argument(
        name = "SOURCE",
        help = "Path to the Kotlin source file containing the target Composable"
    ).optional()

    val designArg by argument(
        name = "DESIGN_TARGET",
        help = "Design browser URL, Figma file key, or local design JSON file"
    ).optional()

    // Named options
    val sourceOption by option(
        "-s", "--source",
        help = "Path to the Kotlin source file"
    )

    val urlOption by option(
        "-u", "--url",
        help = "Direct design browser URL (Figma or Penpot)"
    )

    val fileOption by option(
        "-f", "--file",
        help = "Local design JSON file path or Figma file key"
    )

    val providerOption by option(
        "--provider",
        help = "Explicit design provider override [figma|penpot] (default: auto-detected from URL or JSON)"
    )

    val composableOption by option(
        "-c", "--composable",
        help = "Explicit target @Composable function name override"
    )

    val refresh by option(
        "--refresh",
        help = "Bypass local cache and force live fetch from the design API"
    ).flag(default = false)

    val noCache by option(
        "--no-cache",
        help = "Enforce ephemeral zero-disk caching (RAM-only mode)"
    ).flag(default = false)

    private val figmaOptions by FigmaOptions()

    val toleranceOption by option(
        "--tolerance",
        help = "Maximum allowed dp delta for spacing, padding, sizing, and corner radius checks (default ${ValidationContext.DEFAULT_TOLERANCE_DP})"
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
        help = "Dump normalized canonical IR trees [all|compose|design|figma|penpot]"
    ).optionalValue("all")

    val jsonOption by option(
        "--json",
        help = "Output in machine-readable JSON format for AI agents (shorthand for --format json)"
    ).flag(default = false)

    val verboseOption by option(
        "-v", "--verbose",
        help = "Include default zero metrics in IR dumps, list values that were not compared, " +
            "pretty-print JSON diagnostics, and show where an internal error happened"
    ).flag(default = false)

    val profileOption by option(
        "--profile",
        help = "Measure and print a per-phase millisecond benchmark table to stderr"
    ).flag(default = false)

    val material3Option by option(
        "--material3",
        help = "Material 3 version of the project, e.g. 1.3 or 1.3.2 (default: read from the Gradle files, else 1.4)"
    )

    val watchOption by option(
        "--watch",
        help = "Watch source files for changes and revalidate on save with 150 ms debouncing"
    ).flag(default = false)

    /**
     * Parses CLI options, dispatches IR inspection (`--dump-ir`), persistent watching (`--watch`),
     * or single-shot conformance validation, and maps outcomes to standard compiler exit codes.
     */
    override fun run() {
        when (val action = resolveCommandAction()) {
            is CommandAction.DumpIr -> runWithUpdateNotice(action.format) { executeDumpIr(action) }
            is CommandAction.Watch -> executeWatch(action)
            is CommandAction.Validate -> runWithUpdateNotice(action.format) { executeValidation(action) }
        }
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
        val dumpTarget = resolveDumpTarget()
        val reportFormat = resolveReportFormat()
        val options = IngestionOptions(
            composableName = composableOption,
            refresh = refresh,
            noCache = noCache,
            token = figmaOptions.token,
            profile = profileOption,
            material3Version = resolveMaterial3Version()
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
                target = if (dumpTarget.includesDesign) resolveDesignTarget() else resolveDesignTargetOrNull(),
                options = options
            )
            return CommandAction.DumpIr(request = request, format = reportFormat)
        }

        if (watchOption && failOnWarningOption) {
            usageError("Cannot combine --watch with --fail-on-warning.")
        }

        val request = ValidateRequest(
            sourcePath = resolveSourcePath(),
            target = resolveDesignTarget(),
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
            listNotCompared = verboseOption,
            showStackTrace = verboseOption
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
            ?: usageError("Invalid --dump-ir target '$raw'. Expected 'all', 'compose', 'design', 'figma', or 'penpot'.")
    }

    private fun resolveProviderOverride(): DesignProviderId? {
        val raw = providerOption ?: return null
        return DesignProviderId.fromCliNameOrNull(raw)
            ?: usageError("Invalid --provider '$raw'. Expected 'figma' or 'penpot'.")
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

    /**
     * Reads `--material3`, e.g. `1.3` or `1.3.2`, and stops with a usage error for other text.
     *
     * @return The given version, or `null` when the flag is not set.
     */
    private fun resolveMaterial3Version(): Material3Version? {
        val raw = material3Option ?: return null
        return Material3Version.parse(raw)
            ?: usageError("Invalid --material3 '$raw'. '$raw' is not a Material 3 version such as 1.3 or 1.3.2.")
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
     * Resolves the design target from `--url`, `--file` with `--node-id`, or the positional
     * argument, in that order. Returns null when none is given.
     */
    private fun resolveDesignTargetOrNull(): DesignTarget? {
        val providerOverride = resolveProviderOverride()
        val url = urlOption
        if (!url.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid design URL") {
                DesignTargetResolver.parseUrl(url, providerOverride)
            }
        }

        val file = fileOption
        if (!file.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid design target from --file") {
                DesignTargetResolver.parse(file, figmaOptions.nodeId, providerOverride)
            }
        }

        val arg = designArg
        if (!arg.isNullOrBlank()) {
            return parseTargetOrThrow("Invalid design target '$arg'") {
                DesignTargetResolver.parse(arg, figmaOptions.nodeId, providerOverride)
            }
        }

        return null
    }

    private fun resolveDesignTarget(): DesignTarget {
        return resolveDesignTargetOrNull()
            ?: usageError("Missing design target. Provide DESIGN_TARGET argument, --url, or --file.")
    }

    private inline fun parseTargetOrThrow(contextMessage: String, parseAction: () -> DesignTarget): DesignTarget {
        return try {
            parseAction()
        } catch (e: IllegalArgumentException) {
            usageError("$contextMessage: ${e.message}")
        }
    }


    /**
     * The single action a parsed command line asks for.
     */
    private sealed interface CommandAction {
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
     * JSON shape of `--dump-ir --json`, holding the Compose and/or design IR tree.
     */
    @Serializable
    private data class IrDumpOutput(
        val compose: LayoutNode? = null,
        val design: LayoutNode? = null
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
                    .format(
                        DiffReport(
                            diagnostics = result.diagnostics,
                            notCompared = result.notCompared,
                            material3 = result.material3?.toReportInfo(),
                            provider = result.provider.cliName
                        )
                    )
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
                            DumpTarget.DESIGN -> IrDumpOutput(design = result.figmaIr)
                            DumpTarget.ALL -> IrDumpOutput(compose = result.composeIr, design = result.figmaIr)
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
                val status = JsonStatusOutput("error", failure.message, failure.stackTrace(verboseOption))
                echo(activeSerializer.encodeToString(status), err = true)
            }
            ReportFormat.TERMINAL -> echo(failure.formatForTerminal(baseDir, verboseOption), err = true)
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
        if (result.target.includesDesign) {
            val heading = result.provider?.displayName ?: "Design"
            appendLine("=== $heading Canonical IR ===")
            append(result.figmaIr?.toAsciiTree(verbose = verboseOption, ansiEnabled = colors) ?: "<Empty IR>")
        }
    }

    companion object {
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
