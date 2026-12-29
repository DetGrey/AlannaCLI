package alanna.cli.watch

import alanna.cli.JsonStatusOutput
import alanna.cli.orchestrator.PipelineFailure
import alanna.cli.orchestrator.PipelineOrchestrator
import alanna.cli.orchestrator.ValidateRequest
import alanna.cli.orchestrator.ValidationResult
import alanna.cli.orchestrator.toReportInfo
import alanna.cli.profiler.PipelineProfile
import alanna.cli.profiler.ProfileTableFormatter
import alanna.diff.engine.DiffReport
import alanna.diff.report.DiagnosticReporter
import alanna.diff.report.ReportFormat
import alanna.diff.report.ReporterConfig
import alanna.diff.report.ReporterFactory
import alanna.figma.target.FigmaTarget
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Immutable configuration for a persistent `--watch` daemon session (FR-14, ADR-02).
 *
 * @property request Base validation request executed on startup and subsequent file saves.
 * @property format Output mode (`TERMINAL` for interactive clear-and-reprint, `JSON` for streaming output).
 * @property baseDir Base directory used by diagnostic reporters to relativize clickable file paths.
 * @property ansiEnabled Whether ANSI terminal clearing and color codes should be emitted.
 * @property prettyPrintJson Whether JSON diagnostics should be pretty-printed (`-v`/`--verbose`).
 * @property listNotCompared Whether the values that were not compared are listed (`-v`/`--verbose`).
 * @property showStackTrace Whether an internal error is shown with its stack trace (`-v`/`--verbose`).
 * @property debounceMs Quiet window in milliseconds used to coalesce OS save bursts.
 */
data class WatchSessionConfig(
    val request: ValidateRequest,
    val format: ReportFormat,
    val baseDir: Path,
    val ansiEnabled: Boolean,
    val prettyPrintJson: Boolean,
    val listNotCompared: Boolean = false,
    val showStackTrace: Boolean = false,
    val debounceMs: Long = EventDebouncer.DEFAULT_DEBOUNCE_MS
) {
    init {
        require(debounceMs >= 0L) { "debounceMs must be non-negative, was $debounceMs." }
    }
}

/**
 * Coordinates the interactive `--watch` validation daemon lifecycle (FR-14).
 *
 * Executes an immediate initial validation pass (preserving `--refresh` once on startup to avoid
 * remote rate-limiting during edits), dynamically monitors active source/theme/Figma dependencies
 * via [FileSystemWatcher], coalesces rapid save events with [EventDebouncer], keeps running across
 * syntax errors or temporary file deletions/renames, and cleanly closes resources on shutdown.
 */
class WatchRunner(
    private val config: WatchSessionConfig,
    private val orchestrator: PipelineOrchestrator,
    private val out: (String) -> Unit,
    private val err: (String) -> Unit,
    private val watcher: FileSystemWatcher = createDefaultWatcher(config.request),
    private val timeProvider: () -> LocalTime = LocalTime::now,
    private val nanoTimeProvider: () -> Long = System::nanoTime
) : Closeable {

    @Volatile
    private var activeDebouncer: EventDebouncer? = null

    private val reporter: DiagnosticReporter = createReporter(config)

    private val terminalOutputLock = Any()
    private var lastTerminalFrame: (() -> Unit)? = null
    private var terminalOutputClosed = false
    private var updateNotice: String? = null
    private var updateNoticeShown = false

    /** Files followed since the last successful run, so a failed run does not stop watching them. */
    @Volatile
    private var watchedSourceFiles: Set<Path> = emptySet()

    // Precompute the non-refresh request once so save cycles stay deterministic and rate-limit safe (ADR-03).
    private val revalidationRequest: ValidateRequest = if (config.request.options.refresh) {
        config.request.copy(options = config.request.options.copy(refresh = false))
    } else {
        config.request
    }

    /**
     * Runs the initial validation pass and blocks on [FileSystemWatcher.watchLoop] until [stop] or [close].
     */
    fun start() {
        watcher.updateWatchedFiles(setOf(config.request.sourcePath))
        runValidationCycle(isInitialRun = true)

        val debouncer = EventDebouncer(
            debounceMs = config.debounceMs,
            onError = { throwable ->
                emitStatusMessage(
                    status = "error",
                    terminalMessage = "error: [Watch] Unexpected failure during revalidation: ${throwable.message}"
                )
            },
            onTrigger = {
                runValidationCycle(isInitialRun = false)
            }
        )
        activeDebouncer = debouncer

        try {
            watcher.watchLoop { changedPath ->
                if (changedPath != null && !Files.exists(changedPath)) {
                    orchestrator.invalidateSourceCache(changedPath)
                }
                debouncer.schedule()
            }
        } finally {
            activeDebouncer = null
            debouncer.close()
            watcher.close()
        }
    }

    /**
     * Requests a clean shutdown of the watch loop and pending debouncer tasks.
     */
    fun stop() {
        watcher.stop()
        activeDebouncer?.close()
    }

    /**
     * Stops the watch loop and closes the underlying file system watcher.
     */
    override fun close() {
        synchronized(terminalOutputLock) {
            terminalOutputClosed = true
            lastTerminalFrame = null
        }
        stop()
        watcher.close()
    }

    /**
     * Keeps the notice at the end of the watch frame and redraws an existing ANSI frame without revalidating.
     *
     * @param notice The completed check's message for this session.
     */
    internal fun showUpdateNotice(notice: String) {
        if (config.format != ReportFormat.TERMINAL) return
        synchronized(terminalOutputLock) {
            if (terminalOutputClosed || updateNotice != null) return
            updateNotice = notice
            val frame = lastTerminalFrame ?: return
            if (config.ansiEnabled) frame() else emitUpdateNotice()
        }
    }

    /**
     * Executes a single non-crashing validation cycle and renders results according to [config].
     *
     * @param isInitialRun When true, honors the caller's `refresh` flag; subsequent save cycles use [revalidationRequest].
     */
    internal fun runValidationCycle(isInitialRun: Boolean) {
        val sourcePath = config.request.sourcePath
        if (!Files.isRegularFile(sourcePath)) {
            orchestrator.invalidateSourceCache(sourcePath)
            emitDeletedSourceStatus(sourcePath)
            return
        }

        val effectiveRequest = if (isInitialRun) config.request else revalidationRequest
        when (val result = orchestrator.validate(effectiveRequest)) {
            is ValidationResult.Success -> handleSuccess(result)
            is PipelineFailure -> handleFailure(result)
        }
    }

    /**
     * Updates active directory watches from resolved dependencies and renders validation diagnostics.
     *
     * @param result Successful validation outcome containing diagnostics and discovered source dependencies.
     */
    private fun handleSuccess(result: ValidationResult.Success) {
        watchedSourceFiles = result.watchedSourceFiles
        watcher.updateWatchedFiles(watchedSourceFiles)

        val reportStart = nanoTimeProvider()
        val formatted = reporter.format(DiffReport(result.diagnostics, result.notCompared, result.material3?.toReportInfo()))
        val reportingNanos = (nanoTimeProvider() - reportStart).coerceAtLeast(0L)
        val profile = result.profile
        val renderReport = {
            out(formatted)
            emitProfileIfEnabled(profile, reportingNanos)
        }

        when (config.format) {
            ReportFormat.TERMINAL -> emitTerminalFrame(renderReport)
            ReportFormat.JSON -> renderReport()
        }
    }

    /**
     * Renders a non-crashing pipeline failure notice to `err` for the active output format.
     * The files read before the failure are added to the watch, so saving a broken file, e.g.
     * `Shape.kt`, starts a new run.
     *
     * @param failure Fail-fast source, Figma, configuration or internal failure returned by the orchestrator.
     */
    private fun handleFailure(failure: PipelineFailure) {
        watchedSourceFiles = watchedSourceFiles + failure.watchedSourceFiles
        watcher.updateWatchedFiles(watchedSourceFiles)
        emitStatusMessage(
            status = "error",
            terminalMessage = failure.formatForTerminal(config.baseDir, config.showStackTrace),
            jsonMessage = failure.message,
            stackTrace = failure.stackTrace(config.showStackTrace),
            withBanner = true
        )
    }

    /**
     * Emits a non-crashing pause notice when the target source file is temporarily missing or renamed.
     *
     * @param sourcePath Missing primary Kotlin source file path.
     */
    private fun emitDeletedSourceStatus(sourcePath: Path) {
        val message = "Target file '${sourcePath.fileName}' deleted or renamed; pausing validation and waiting for changes..."
        emitStatusMessage(
            status = "paused",
            terminalMessage = message,
            withBanner = true
        )
    }

    /**
     * Saves and emits one complete terminal frame so an arriving notice cannot interrupt its output.
     */
    private fun emitTerminalFrame(renderReport: () -> Unit) {
        synchronized(terminalOutputLock) {
            if (terminalOutputClosed) return
            val header = formatTerminalBanner()
            // The notice comes after the report, so the findings are read first.
            val frame = {
                out(header)
                renderReport()
                emitUpdateNotice()
            }
            lastTerminalFrame = frame
            frame()
        }
    }

    /**
     * Prints the session notice after the report, or just once when the terminal keeps its history.
     */
    private fun emitUpdateNotice() {
        val notice = updateNotice ?: return
        if (config.ansiEnabled || !updateNoticeShown) {
            err(notice)
            updateNoticeShown = true
        }
    }

    /**
     * Formats the banner at validation time so a notice-only redraw keeps its timestamp.
     */
    private fun formatTerminalBanner(): String {
        val timestamp = timeProvider().format(TIME_FORMATTER)
        val fileName = config.request.sourcePath.fileName?.toString() ?: config.request.sourcePath.toString()
        return if (config.ansiEnabled) {
            "${ANSI_CLEAR_SCREEN}[$timestamp] Watching $fileName (Ctrl+C to stop)\n"
        } else {
            "--- [$timestamp] Watching $fileName (Ctrl+C to stop) ---\n"
        }
    }

    private fun emitProfileIfEnabled(profile: PipelineProfile?, reportingNanos: Long) {
        if (profile == null) {
            return
        }
        err("")
        err(ProfileTableFormatter.formatWithReporting(profile, reportingNanos))
    }

    /**
     * Emits a non-crashing status or error notice to `err` formatted for the active [ReportFormat].
     *
     * @param status Machine-readable JSON status label (e.g. `"error"` or `"paused"`).
     * @param terminalMessage Human-readable message emitted in terminal mode.
     * @param jsonMessage Message payload encoded in JSON mode (defaults to [terminalMessage]).
     * @param stackTrace Stack trace of an internal error for JSON mode, or `null`.
     * @param withBanner Whether to emit the terminal clear/timestamp banner before writing to `err`.
     */
    private fun emitStatusMessage(
        status: String,
        terminalMessage: String,
        jsonMessage: String = terminalMessage,
        stackTrace: String? = null,
        withBanner: Boolean = false
    ) {
        when (config.format) {
            ReportFormat.TERMINAL -> {
                if (withBanner) {
                    emitTerminalFrame { err(terminalMessage) }
                } else {
                    synchronized(terminalOutputLock) {
                        if (terminalOutputClosed) return
                        // A redraw of the old frame would erase the unframed error.
                        lastTerminalFrame = null
                        err(terminalMessage)
                    }
                }
            }
            ReportFormat.JSON -> emitJsonStatusError(JsonStatusOutput(status, jsonMessage, stackTrace))
        }
    }

    private fun emitJsonStatusError(status: JsonStatusOutput) {
        val serializer = if (config.prettyPrintJson) PRETTY_JSON else COMPACT_JSON
        err(serializer.encodeToString(status))
    }

    companion object {
        internal const val ANSI_CLEAR_SCREEN: String = "\u001B[2J\u001B[H"

        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        private val COMPACT_JSON = Json { encodeDefaults = false }
        private val PRETTY_JSON = Json {
            prettyPrint = true
            encodeDefaults = false
        }

        /**
         * Creates the terminal or JSON reporter for the watch session.
         */
        private fun createReporter(config: WatchSessionConfig): DiagnosticReporter {
            val reporterConfig = when (config.format) {
                ReportFormat.TERMINAL -> ReporterConfig.Terminal(
                    baseDir = config.baseDir,
                    ansiEnabled = config.ansiEnabled,
                    listNotCompared = config.listNotCompared
                )
                ReportFormat.JSON -> ReporterConfig.Json(
                    baseDir = config.baseDir,
                    prettyPrint = config.prettyPrintJson,
                    listNotCompared = config.listNotCompared
                )
            }
            return ReporterFactory.create(reporterConfig)
        }

        private fun createDefaultWatcher(request: ValidateRequest): FileSystemWatcher {
            val localFigmaFile = (request.target as? FigmaTarget.LocalFile)?.jsonPath
            return FileSystemWatcher(
                primarySourceFile = request.sourcePath,
                watchedLocalFigmaFile = localFigmaFile
            )
        }
    }
}
