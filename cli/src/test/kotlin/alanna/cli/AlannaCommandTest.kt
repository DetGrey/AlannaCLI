package alanna.cli

import alanna.cli.orchestrator.DumpIrRequest
import alanna.cli.orchestrator.DumpIrResult
import alanna.cli.orchestrator.DumpTarget
import alanna.cli.orchestrator.PipelineFailure
import alanna.cli.orchestrator.PipelineOrchestrator
import alanna.cli.orchestrator.ValidateRequest
import alanna.cli.orchestrator.ValidationResult
import alanna.cli.profiler.PhaseTiming
import alanna.cli.profiler.PipelinePhase
import alanna.cli.profiler.PipelineProfile
import alanna.cli.update.InstallChannel
import alanna.cli.update.PendingUpdateCheck
import alanna.cli.update.UpdateNotifier
import alanna.cli.watch.WatchSessionConfig
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.report.ReportFormat
import alanna.diff.report.TerminalConsoleReporter
import alanna.figma.target.FigmaTarget
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.PrintMessage
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.testing.test
import com.github.ajalt.mordant.rendering.AnsiLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [AlannaCommand], verifying CLI argument parsing, validation/dump flags,
 * reporter selection via `ReporterFactory`, and compiler exit codes `0`/`1`/`2`.
 */
class AlannaCommandTest {

    private val baseDir: Path = Path.of("MyApp").toAbsolutePath()

    private class RecordingOrchestrator(
        private val validateStub: ValidationResult = ValidationResult.Success(
            diagnostics = emptyList(),
            composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
            figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        ),
        private val dumpStub: DumpIrResult = DumpIrResult.Success(
            target = DumpTarget.ALL,
            composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
            figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        )
    ) : PipelineOrchestrator {
        var recordedValidateRequest: ValidateRequest? = null
        var recordedDumpIrRequest: DumpIrRequest? = null
        var isClosed = false

        /**
         * Records the request and returns the stubbed validation result.
         */
        override fun validate(request: ValidateRequest): ValidationResult {
            recordedValidateRequest = request
            return validateStub
        }

        /**
         * Records the request and returns the stubbed IR dump result.
         */
        override fun dumpIr(request: DumpIrRequest): DumpIrResult {
            recordedDumpIrRequest = request
            return dumpStub
        }

        /**
         * Marks the fake as closed so tests can check that the command closes the orchestrator.
         */
        override fun close() {
            isClosed = true
        }
    }

    /**
     * Checks that positional arguments are parsed into Kotlin source path and Figma target URL
     * and forwarded to `PipelineOrchestrator.validate` with default tolerance.
     */
    @Test
    fun `parses positional arguments into ValidateRequest`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator().also { capturedOrchestrator = it } },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(
            listOf("Screen.kt", "https://www.figma.com/design/testKey/Doc?node-id=1-65")
        )

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val orchestrator = assertNotNull(capturedOrchestrator)
        val request = assertNotNull(orchestrator.recordedValidateRequest)
        assertNull(orchestrator.recordedDumpIrRequest)
        assertEquals(Path.of("Screen.kt"), request.sourcePath)
        assertEquals(ValidationContext.DEFAULT_TOLERANCE_DP, request.toleranceDp)
        val target = assertIs<FigmaTarget.Remote>(request.target)
        assertEquals("testKey", target.fileKey)
        assertEquals("1:65", target.nodeId)
        assertTrue(orchestrator.isClosed)
    }

    /**
     * Checks that explicit named options override or specify source, url, refresh, no-cache,
     * token, and tolerance flags.
     */
    @Test
    fun `parses explicit named flags into ValidateRequest`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator().also { capturedOrchestrator = it } },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(
            listOf(
                "-s", "app/MyScreen.kt",
                "-u", "https://www.figma.com/design/key123/Doc?node-id=4-20",
                "-c", "CustomScreen",
                "--refresh",
                "--no-cache",
                "-t", "test_token_xyz",
                "--tolerance", "2.5"
            )
        )

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val request = assertNotNull(capturedOrchestrator?.recordedValidateRequest)
        assertEquals(Path.of("app/MyScreen.kt"), request.sourcePath)
        assertEquals(2.5f, request.toleranceDp)
        assertEquals("CustomScreen", request.options.composableName)
        assertTrue(request.options.refresh)
        assertTrue(request.options.noCache)
        assertEquals("test_token_xyz", request.options.token)
        val target = assertIs<FigmaTarget.Remote>(request.target)
        assertEquals("key123", target.fileKey)
        assertEquals("4:20", target.nodeId)
    }

    /**
     * Checks that `--file` and `--node-id` flags allow manual parameter specification.
     */
    @Test
    fun `parses file and node-id flags`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator().also { capturedOrchestrator = it } },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(
            listOf(
                "--source", "Screen.kt",
                "--file", "fileKeyAbc",
                "--node-id", "10-20"
            )
        )

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val request = assertNotNull(capturedOrchestrator?.recordedValidateRequest)
        val target = assertIs<FigmaTarget.Remote>(request.target)
        assertEquals("fileKeyAbc", target.fileKey)
        assertEquals("10:20", target.nodeId)
    }

    /**
     * Checks that UsageError is thrown when source file argument is missing.
     */
    @Test
    fun `throws UsageError when source is missing`() {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("-u", "https://www.figma.com/design/key123/Doc?node-id=1-65"))
        }
        assertTrue(exception.message?.contains("Missing Kotlin source file") == true)
    }

    /**
     * Checks that UsageError is thrown when Figma design target is missing.
     */
    @Test
    fun `throws UsageError when Figma target is missing`() {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("Screen.kt"))
        }
        assertTrue(exception.message?.contains("Missing Figma design target") == true)
    }

    /**
     * Checks that fatal pipeline failures emit exit code 2 (compiler fatal error) and print
     * formatted diagnostics to stderr in both terminal and JSON modes.
     */
    @ParameterizedTest(name = "returns exit code 2 on {0} (json={1})")
    @MethodSource("pipelineErrorCases")
    fun `exits with status code 2 on fatal pipeline failures`(
        @Suppress("UNUSED_PARAMETER") caseName: String,
        useJsonFormat: Boolean,
        failure: PipelineFailure,
        expectedStderrSnippet: String
    ) {
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator(validateStub = failure) },
            baseDir = baseDir,
            ansiEnabled = false
        )
        val args = buildList {
            add("Screen.kt")
            add("https://www.figma.com/design/key/Doc?node-id=1-65")
            if (useJsonFormat) {
                add("--format")
                add("json")
            }
        }

        val result = command.test(args)

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stdout.isEmpty())
        if (useJsonFormat) {
            val payload = Json.parseToJsonElement(result.stderr).jsonObject
            assertEquals("error", payload["status"]?.jsonPrimitive?.content)
            assertEquals(failure.message, payload["message"]?.jsonPrimitive?.content)
        } else {
            assertTrue(result.stderr.contains(expectedStderrSnippet))
        }
    }

    /**
     * Verifies compiler exit code mapping (`0` for OK or warnings-only, `1` for errors or
     * warnings when `--fail-on-warning` is active).
     */
    @ParameterizedTest(name = "{0} -> exit code {2}")
    @MethodSource("validationExitCodeCases")
    fun `maps validation diagnostics and fail-on-warning flag to compiler exit codes`(
        @Suppress("UNUSED_PARAMETER") caseName: String,
        diagnostics: List<LayoutDiagnostic>,
        expectedExitCode: Int,
        extraArgs: List<String>
    ) {
        val command = AlannaCommand(
            orchestratorFactory = {
                RecordingOrchestrator(
                    validateStub = ValidationResult.Success(
                        diagnostics = diagnostics,
                        composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
                    )
                )
            },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(
            argv = listOf("Screen.kt", "figma.json") + extraArgs,
            ansiLevel = AnsiLevel.ANSI16
        )

        assertEquals(expectedExitCode, result.statusCode)
    }

    /**
     * Verifies that `--tolerance` rejects negative, non-finite, and non-numeric values with exit code 2.
     */
    @ParameterizedTest(name = "rejects invalid --tolerance value {0} with exit code 2")
    @ValueSource(strings = ["-1.0", "-0.01", "NaN", "Infinity", "not-a-number"])
    fun `rejects invalid tolerance values with exit code 2`(invalidTolerance: String) {
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator() },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(listOf("Screen.kt", "figma.json", "--tolerance", invalidTolerance))

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
    }

    /**
     * Verifies that conflicting or unrecognized flag combinations fail fast with exit code 2.
     */
    @ParameterizedTest(name = "rejects invalid flag combination {0} with exit code 2")
    @MethodSource("invalidFlagCombinations")
    fun `rejects conflicting or unsupported flag combinations with exit code 2`(
        extraArgs: List<String>,
        expectedErrorSnippet: String
    ) {
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator() },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(
            argv = listOf("Screen.kt", "figma.json") + extraArgs,
            ansiLevel = AnsiLevel.ANSI16
        )

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains(expectedErrorSnippet))
    }

    /**
     * Verifies that terminal validation output renders ANSI colors when enabled and omits all ANSI
     * escape codes when either `--no-color` is passed or `ansiEnabled` (`NO_COLOR`) is false.
     */
    @ParameterizedTest(name = "ansiEnabled={0}, extraArgs={1} -> expectAnsi={2}")
    @MethodSource("terminalColorCases")
    fun `controls terminal ANSI colors via NO_COLOR default and --no-color flag`(
        defaultAnsiEnabled: Boolean,
        extraArgs: List<String>,
        expectAnsiEscapes: Boolean
    ) {
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp spacing, found 24dp.",
            expected = "16dp",
            actual = "24dp",
            sourceLocation = SourceLocation(baseDir.resolve(Path.of("app", "src", "Screen.kt")).toString(), 15, 9)
        )
        val command = AlannaCommand(
            orchestratorFactory = {
                RecordingOrchestrator(
                    validateStub = ValidationResult.Success(
                        diagnostics = listOf(diagnostic),
                        composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
                    )
                )
            },
            baseDir = baseDir,
            ansiEnabled = defaultAnsiEnabled
        )

        val result = command.test(
            argv = listOf("Screen.kt", "figma.json") + extraArgs,
            ansiLevel = AnsiLevel.ANSI16
        )

        assertEquals(AlannaCommand.EXIT_CODE_VALIDATION_ERROR, result.statusCode)
        assertTrue(result.stdout.startsWith("app/src/Screen.kt:15:9: "))
        if (expectAnsiEscapes) {
            assertTrue(result.stdout.contains(TerminalConsoleReporter.ANSI_RED))
        } else {
            assertFalse(result.stdout.contains('\u001B'))
        }
    }

    /**
     * Verifies that `--format json` and `--json` emit compact single-line agent JSON by default
     * and multi-line pretty-printed JSON with `--verbose`, matching the expected semantic schema.
     */
    @ParameterizedTest(name = "args={0} pretty={1}")
    @MethodSource("jsonReportCases")
    fun `formats validation diagnostics via JsonAgentReporter for --format json and --json`(
        formatArgs: List<String>,
        expectPrettyPrinted: Boolean
    ) {
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp spacing, found 24dp.",
            expected = "16dp",
            actual = "24dp",
            sourceLocation = SourceLocation(baseDir.resolve(Path.of("app", "src", "Screen.kt")).toString(), 15, 9),
            figmaNodeId = "1:46",
            figmaNodeName = "HeaderColumn"
        )
        val command = AlannaCommand(
            orchestratorFactory = {
                RecordingOrchestrator(
                    validateStub = ValidationResult.Success(
                        diagnostics = listOf(diagnostic),
                        composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
                    )
                )
            },
            baseDir = baseDir,
            ansiEnabled = true
        )

        val result = command.test(listOf("Screen.kt", "figma.json") + formatArgs)

        assertEquals(AlannaCommand.EXIT_CODE_VALIDATION_ERROR, result.statusCode)
        val trimmed = result.stdout.trim()
        assertEquals(expectPrettyPrinted, trimmed.contains('\n'))

        val json = Json.parseToJsonElement(trimmed).jsonObject
        assertEquals("fail", json["status"]?.jsonPrimitive?.content)
        assertEquals(1, json["errors"]?.jsonPrimitive?.int)
        assertEquals(0, json["warnings"]?.jsonPrimitive?.int)
        val entry = json["diagnostics"]?.jsonArray?.single()?.jsonObject
        assertNotNull(entry)
        assertEquals("SPACING_MISMATCH", entry["rule"]?.jsonPrimitive?.content)
        assertEquals("app/src/Screen.kt", entry["file"]?.jsonPrimitive?.content)
        assertEquals(15, entry["line"]?.jsonPrimitive?.int)
        assertEquals(9, entry["col"]?.jsonPrimitive?.int)
    }

    /**
     * Checks that `--version` flag outputs the current semantic version.
     */
    @Test
    fun `parses version flag and prints current version`() {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)
        val exception = assertFailsWith<PrintMessage> {
            command.parse(listOf("--version"))
        }
        assertEquals(exception.message?.contains(AlannaVersion.CURRENT), true)
    }

    /**
     * Verifies that an explicit check reports the package status without using validation or the daily stamp.
     */
    @ParameterizedTest
    @CsvSource(
        "0.3.1, 0, 'Alanna 0.3.1 is available. You''re running 0.3.0. Upgrade with `scoop update alanna`.'",
        "0.3.0, 0, 'Alanna 0.3.0 is up to date.'",
        "0.2.2, 0, 'You''re running Alanna 0.3.0. The latest published package is 0.2.2.'",
        "malformed, 2, 'Could not check the published Alanna version on GitHub.'",
        ", 2, 'Could not check the published Alanna version on GitHub.'"
    )
    fun `reports explicit update checks without running validation`(
        latestVersion: String?,
        expectedStatus: Int,
        expectedMessage: String
    ) {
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
        val command = AlannaCommand(orchestratorFactory = { error("Explicit checks do not validate inputs") })
        command.checkForUpdates = notifier::checkNow
        command.startUpdateCheck = { error("Explicit checks do not start an automatic check") }

        val result = command.test(listOf("--check-for-updates"))

        assertEquals(expectedStatus, result.statusCode)
        if (expectedStatus == AlannaCommand.EXIT_CODE_OK) {
            assertEquals(expectedMessage, result.stdout.trim())
            assertEquals("", result.stderr)
        } else {
            assertEquals(expectedMessage, result.stderr.trim())
            assertEquals("", result.stdout)
        }
    }

    /**
     * Verifies that mutually exclusive inputs are rejected before the explicit network request.
     */
    @ParameterizedTest
    @ValueSource(strings = ["--json", "--watch", "--dump-ir", "Screen.kt"])
    fun `rejects combining an explicit update check with validation modes or inputs`(argument: String) {
        val command = AlannaCommand(orchestratorFactory = { error("Update checks do not validate inputs") })
        command.checkForUpdates = { error("The conflicting argument must prevent the update check") }

        val result = command.test(listOf("--check-for-updates", argument))

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("Use --check-for-updates without validation inputs"))
    }

    /**
     * Verifies that a completed update check writes to stderr without changing validation output or status.
     */
    @Test
    fun `prints an update notice separately from terminal validation results`() {
        val notice = "Alanna 0.2.3 is available. Upgrade with `scoop update alanna`."
        val task = FutureTask<String?> { notice }.apply { run() }
        val command = AlannaCommand(orchestratorFactory = { RecordingOrchestrator() }, ansiEnabled = false)
        command.startUpdateCheck = { PendingUpdateCheck(task) }

        val result = command.test(listOf("Screen.kt", "figma.json"))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        assertEquals(TerminalConsoleReporter.CONFORMING_MESSAGE, result.stdout.trim())
        assertEquals(notice, result.stderr.trim())
    }

    /**
     * Verifies that machine-readable and zero-disk runs skip the update check before accessing its cache.
     */
    @ParameterizedTest
    @CsvSource("--json,", "--format,json", "--no-cache,")
    fun `does not start an update check for JSON or no-cache runs`(flag: String, value: String?) {
        val command = AlannaCommand(orchestratorFactory = { RecordingOrchestrator() }, ansiEnabled = false)
        command.startUpdateCheck = { error("This command must not start an update check") }

        val result = command.test(listOf("Screen.kt", "figma.json") + listOfNotNull(flag, value))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        assertEquals("", result.stderr)
    }

    /**
     * Checks that `--help` flag outputs usage documentation and exits.
     */
    @Test
    fun `parses help flag and prints usage instructions`() {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)
        assertFailsWith<PrintHelpMessage> {
            command.parse(listOf("--help"))
        }
        val help = assertNotNull(command.getFormattedHelp())
        assertTrue(help.contains("Usage:"))
        assertFalse(Regex("""\b(?:FR|NFR|ADR)-\d+\b""").containsMatchIn(help))
    }

    /**
     * Checks that `--dump-ir` variants route through `PipelineOrchestrator.dumpIr` with the
     * matching `DumpTarget` and selective source/target arguments.
     */
    @ParameterizedTest
    @MethodSource("dumpIrArgumentCases")
    fun `parses dump-ir variants correctly`(
        args: List<String>,
        expectedDumpTarget: DumpTarget,
        expectSource: Boolean,
        expectFigmaTarget: Boolean
    ) {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator().also { capturedOrchestrator = it } },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(args)

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val orchestrator = assertNotNull(capturedOrchestrator)
        assertNull(orchestrator.recordedValidateRequest)
        val request = assertNotNull(orchestrator.recordedDumpIrRequest)
        assertEquals(expectedDumpTarget, request.dumpTarget)
        if (expectSource) {
            assertEquals(Path.of("Screen.kt"), request.sourcePath)
        } else {
            assertNull(request.sourcePath)
        }
        if (expectFigmaTarget) {
            assertNotNull(request.target)
        } else {
            assertNull(request.target)
        }
    }

    /**
     * Checks that `--dump-ir --format json` outputs semantic IR JSON identically to `--dump-ir --json`.
     */
    @Test
    fun `supports --format json with --dump-ir`() {
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator() },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(listOf("Screen.kt", "figma.json", "--dump-ir", "--format", "json"))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val json = Json.parseToJsonElement(result.stdout).jsonObject
        assertNotNull(json["compose"])
        assertNotNull(json["figma"])
    }

    /**
     * Checks that `--profile` forwards `options.profile = true`, appends Diagnostic reporting,
     * and writes the benchmark table to stderr while leaving stdout clean in terminal, JSON, and error runs.
     */
    @ParameterizedTest(name = "profile output on stderr with args={0}, expectedExit={2}")
    @MethodSource("profileCommandCases")
    fun `writes Pipeline Profile table to stderr while keeping stdout clean across modes`(
        extraArgs: List<String>,
        diagnostics: List<LayoutDiagnostic>,
        expectedExitCode: Int,
        expectJsonStdout: Boolean
    ) {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val stubProfile = PipelineProfile(
            phases = listOf(
                PhaseTiming(PipelinePhase.PSI_PARSE, 12_000_000L),
                PhaseTiming(PipelinePhase.COMPOSE_IR, 18_000_000L),
                PhaseTiming(PipelinePhase.FIGMA_INGESTION, 4_000_000L, detail = "cache hit"),
                PhaseTiming(PipelinePhase.FIGMA_IR, 3_000_000L),
                PhaseTiming(PipelinePhase.DIFFING, 5_000_000L)
            )
        )
        val command = AlannaCommand(
            orchestratorFactory = {
                RecordingOrchestrator(
                    validateStub = ValidationResult.Success(
                        diagnostics = diagnostics,
                        composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        profile = stubProfile
                    ),
                    dumpStub = DumpIrResult.Success(
                        target = DumpTarget.ALL,
                        composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
                        profile = stubProfile.copy(phases = stubProfile.phases.dropLast(1))
                    )
                ).also { capturedOrchestrator = it }
            },
            baseDir = baseDir,
            ansiEnabled = false
        )

        val result = command.test(listOf("Screen.kt", "figma.json", "--profile") + extraArgs)

        assertEquals(expectedExitCode, result.statusCode)
        val orchestrator = assertNotNull(capturedOrchestrator)
        val profileForwarded = orchestrator.recordedValidateRequest?.options?.profile
            ?: orchestrator.recordedDumpIrRequest?.options?.profile
        assertEquals(true, profileForwarded)

        assertTrue(result.stderr.contains("Pipeline Profile"))
        assertTrue(result.stderr.contains(PipelinePhase.REPORTING.label))
        assertTrue(result.stderr.contains("Total (local)"))
        assertFalse(result.stdout.contains("Pipeline Profile"))
        if (expectJsonStdout) {
            Json.parseToJsonElement(result.stdout.trim()).jsonObject
        }
    }

    /**
     * Checks that selective `--dump-ir` flag throws UsageError when required target argument is missing.
     */
    @ParameterizedTest
    @CsvSource(
        "--dump-ir=compose, Missing Kotlin source file",
        "--dump-ir=figma, Missing Figma design target"
    )
    fun `throws UsageError when required argument for dump-ir target is missing`(
        flag: String,
        expectedErrorSubstring: String
    ) {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf(flag))
        }
        assertEquals(exception.message?.contains(expectedErrorSubstring), true)
    }

    /**
     * Checks that invalid `--dump-ir` target values trigger a UsageError.
     */
    @Test
    fun `throws UsageError on invalid dump-ir target value`() {
        val command = AlannaCommand(baseDir = baseDir, ansiEnabled = false)

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("Screen.kt", "figma.json", "--dump-ir=unknown"))
        }
        assertEquals(exception.message?.contains("Invalid --dump-ir target"), true)
    }

    /**
     * Checks that verbose flags (`-v` and `--verbose`) are parsed cleanly.
     */
    @Test
    fun `parses verbose flags correctly`() {
        val command = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator() },
            baseDir = baseDir,
            ansiEnabled = false
        )
        command.parse(listOf("Screen.kt", "figma.json", "--verbose"))
        assertEquals(true, command.verboseOption)

        val commandShort = AlannaCommand(
            orchestratorFactory = { RecordingOrchestrator() },
            baseDir = baseDir,
            ansiEnabled = false
        )
        commandShort.parse(listOf("Screen.kt", "figma.json", "-v"))
        assertEquals(true, commandShort.verboseOption)
    }

    /**
     * Checks that `--watch` dispatches `CommandAction.Watch` with resolved format, color, and
     * ingestion options without entering single-shot validation.
     */
    @ParameterizedTest(name = "watch flags {0} -> format={1}, ansi={2}, refresh={3}")
    @MethodSource("watchCommandCases")
    fun `dispatches --watch action with resolved WatchSessionConfig`(
        extraArgs: List<String>,
        expectedFormat: ReportFormat,
        expectedAnsi: Boolean,
        expectedRefresh: Boolean
    ) {
        var capturedConfig: WatchSessionConfig? = null
        val orchestrator = RecordingOrchestrator()
        val command = AlannaCommand(
            orchestratorFactory = { error("Single-shot factory must not run in --watch mode") },
            baseDir = baseDir,
            ansiEnabled = true,
            watchOrchestratorFactory = { orchestrator },
            watchRunnerStarter = { config, _, _, _ -> capturedConfig = config }
        )

        val result = command.test(listOf("Screen.kt", "figma.json", "--watch") + extraArgs)

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        val config = assertNotNull(capturedConfig)
        assertEquals(expectedFormat, config.format)
        assertEquals(expectedAnsi, config.ansiEnabled)
        assertEquals(expectedRefresh, config.request.options.refresh)
    }

    companion object {
        /**
         * Supplies the cases for `reads the cache scope from the clear-cache value`.
         */
        @JvmStatic
        fun clearCacheScopes(): Stream<Arguments> = Stream.of(
            Arguments.of("all", AlannaCommand.CacheScope.All),
            Arguments.of("https://www.figma.com/design/abc123/App", AlannaCommand.CacheScope.FigmaFile("abc123")),
            Arguments.of("https://www.figma.com/design/abc123/App?node-id=108-559", AlannaCommand.CacheScope.Frame("abc123", "108:559"))
        )

        /**
         * Supplies the cases for `exits with status code 2 on fatal pipeline failures`.
         */
        @JvmStatic
        fun pipelineErrorCases(): Stream<Arguments> = Stream.of(
            Arguments.of(
                "SourceError terminal",
                false,
                PipelineFailure.SourceError(
                    message = "Unresolved composable",
                    location = SourceLocation("Screen.kt", 12, 5)
                ),
                "Screen.kt:12:5: error: Unresolved composable"
            ),
            Arguments.of(
                "FigmaError terminal",
                false,
                PipelineFailure.FigmaError(message = "401 Unauthorized"),
                "error: [Figma Ingestion] 401 Unauthorized"
            ),
            Arguments.of(
                "ConfigurationError json",
                true,
                PipelineFailure.ConfigurationError(message = "Source file does not exist"),
                "Source file does not exist"
            )
        )

        /**
         * Supplies the cases for `maps validation diagnostics and fail-on-warning flag to compiler exit codes`.
         */
        @JvmStatic
        fun validationExitCodeCases(): Stream<Arguments> {
            val warning = LayoutDiagnostic(
                ruleId = "REDUNDANT_BOX_WARNING",
                severity = DiagnosticSeverity.WARNING,
                message = "Redundant single-child Box wrapper flattened."
            )
            val error = LayoutDiagnostic(
                ruleId = "SPACING_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Expected 16dp spacing, found 8dp."
            )
            return Stream.of(
                Arguments.of("conforming (empty)", emptyList<LayoutDiagnostic>(), AlannaCommand.EXIT_CODE_OK, emptyList<String>()),
                Arguments.of("warnings only without flag", listOf(warning), AlannaCommand.EXIT_CODE_OK, emptyList<String>()),
                Arguments.of("warnings only with --fail-on-warning", listOf(warning), AlannaCommand.EXIT_CODE_VALIDATION_ERROR, listOf("--fail-on-warning")),
                Arguments.of("error diagnostic", listOf(error), AlannaCommand.EXIT_CODE_VALIDATION_ERROR, emptyList<String>()),
                Arguments.of("error and warning", listOf(warning, error), AlannaCommand.EXIT_CODE_VALIDATION_ERROR, emptyList<String>())
            )
        }

        /**
         * Supplies the cases for `rejects conflicting or unsupported flag combinations with exit code 2`.
         */
        @JvmStatic
        fun invalidFlagCombinations(): Stream<Arguments> = Stream.of(
            Arguments.of(listOf("--format", "xml"), "Unsupported report format"),
            Arguments.of(listOf("--json", "--format", "terminal"), "Cannot combine --json with --format terminal"),
            Arguments.of(listOf("--dump-ir", "--tolerance", "2.0"), "Cannot combine --dump-ir with --tolerance or --fail-on-warning"),
            Arguments.of(listOf("--dump-ir", "--fail-on-warning"), "Cannot combine --dump-ir with --tolerance or --fail-on-warning"),
            Arguments.of(listOf("--watch", "--dump-ir"), "Cannot combine --watch with --dump-ir"),
            Arguments.of(listOf("--watch", "--fail-on-warning"), "Cannot combine --watch with --fail-on-warning")
        )

        /**
         * Supplies the cases for `dispatches --watch action with resolved WatchSessionConfig`.
         */
        @JvmStatic
        fun watchCommandCases(): Stream<Arguments> = Stream.of(
            Arguments.of(emptyList<String>(), ReportFormat.TERMINAL, true, false),
            Arguments.of(listOf("--no-color", "--refresh"), ReportFormat.TERMINAL, false, true),
            Arguments.of(listOf("--json"), ReportFormat.JSON, true, false)
        )

        /**
         * Supplies the cases for `controls terminal ANSI colors via NO_COLOR default and --no-color flag`.
         */
        @JvmStatic
        fun terminalColorCases(): Stream<Arguments> = Stream.of(
            Arguments.of(true, emptyList<String>(), true),
            Arguments.of(true, listOf("--no-color"), false),
            Arguments.of(false, emptyList<String>(), false)
        )

        /**
         * Supplies the cases for `formats validation diagnostics via JsonAgentReporter for --format json and --json`.
         */
        @JvmStatic
        fun jsonReportCases(): Stream<Arguments> = Stream.of(
            Arguments.of(listOf("--format", "json"), false),
            Arguments.of(listOf("--json"), false),
            Arguments.of(listOf("--format", "json", "--verbose"), true),
            Arguments.of(listOf("--json", "-v"), true),
            Arguments.of(listOf("--json", "--format", "json"), false)
        )

        /**
         * Supplies the cases for `writes Pipeline Profile table to stderr while keeping stdout clean across modes`.
         */
        @JvmStatic
        fun profileCommandCases(): Stream<Arguments> {
            val errorDiag = LayoutDiagnostic(
                ruleId = "SPACING_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Expected 16dp spacing, found 8dp.",
                expected = "16dp",
                actual = "8dp",
                sourceLocation = SourceLocation("Screen.kt", 10, 5)
            )
            return Stream.of(
                Arguments.of(emptyList<String>(), emptyList<LayoutDiagnostic>(), AlannaCommand.EXIT_CODE_OK, false),
                Arguments.of(emptyList<String>(), listOf(errorDiag), AlannaCommand.EXIT_CODE_VALIDATION_ERROR, false),
                Arguments.of(listOf("--json"), listOf(errorDiag), AlannaCommand.EXIT_CODE_VALIDATION_ERROR, true),
                Arguments.of(listOf("--dump-ir"), emptyList<LayoutDiagnostic>(), AlannaCommand.EXIT_CODE_OK, false),
                Arguments.of(listOf("--dump-ir", "--json"), emptyList<LayoutDiagnostic>(), AlannaCommand.EXIT_CODE_OK, true)
            )
        }

        /**
         * Supplies the cases for `parses dump-ir variants correctly`.
         */
        @JvmStatic
        fun dumpIrArgumentCases(): Stream<Arguments> = Stream.of(
            Arguments.of(
                listOf("Screen.kt", "https://www.figma.com/design/testKey/Doc?node-id=1-65", "--dump-ir"),
                DumpTarget.ALL,
                true,
                true
            ),
            Arguments.of(
                listOf("Screen.kt", "--dump-ir=compose"),
                DumpTarget.COMPOSE,
                true,
                false
            ),
            Arguments.of(
                listOf("-u", "https://www.figma.com/design/testKey/Doc?node-id=1-65", "--dump-ir=figma"),
                DumpTarget.FIGMA,
                false,
                true
            )
        )
    }

    /**
     * Verifies that --clear-cache turns its value into the frame, file or whole cache to delete.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("clearCacheScopes")
    fun `reads the cache scope from the clear-cache value`(value: String, expected: AlannaCommand.CacheScope) {
        val command = AlannaCommand(orchestratorFactory = { error("Clearing the cache does not validate") })
        var scope: AlannaCommand.CacheScope? = null
        command.clearFigmaCache = { scope = it; 0 to Path.of("cache-dir") }

        command.test(listOf("--clear-cache=$value"))

        assertEquals(expected, scope)
    }

    /**
     * Verifies that --clear-cache reports how many responses were deleted, for what and from which folder.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "all, 3, Deleted 3 cached Figma responses from",
        "https://www.figma.com/design/abc123/App, 1, Deleted 1 cached Figma response for file abc123 from",
        "https://www.figma.com/design/abc123/App?node-id=108-559, 0, Deleted 0 cached Figma responses for frame 108:559 in file abc123 from"
    )
    fun `reports what clear-cache deleted`(value: String, deleted: Int, expectedStart: String) {
        val command = AlannaCommand(orchestratorFactory = { error("Clearing the cache does not validate") })
        command.clearFigmaCache = { deleted to Path.of("cache-dir") }

        val result = command.test(listOf("--clear-cache=$value"))

        assertEquals(AlannaCommand.EXIT_CODE_OK, result.statusCode)
        assertEquals("$expectedStart ${Path.of("cache-dir")}.", result.stdout.trim())
    }

    /**
     * Verifies that --clear-cache without a value, with a local file or with another link is a usage error.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "--clear-cache, --clear-cache needs a value",
        "--clear-cache=figma/screen.json, Local Figma JSON files are not cached",
        "--clear-cache=https://example.com/design, Invalid Figma URL"
    )
    fun `rejects a missing or invalid clear-cache value`(argument: String, expectedMessage: String) {
        val command = AlannaCommand(orchestratorFactory = { error("Clearing the cache does not validate") })
        command.clearFigmaCache = { error("An invalid value must prevent clearing the cache") }

        val result = command.test(listOf(argument))

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains(expectedMessage), result.stderr)
    }

    /**
     * Verifies that --clear-cache combined with a validation mode or input is a usage error.
     */
    @ParameterizedTest
    @ValueSource(strings = ["--json", "--watch", "--dump-ir", "--check-for-updates", "Screen.kt"])
    fun `rejects combining clear-cache with validation modes or inputs`(argument: String) {
        val command = AlannaCommand(orchestratorFactory = { error("Clearing the cache does not validate") })
        command.clearFigmaCache = { error("The conflicting argument must prevent clearing the cache") }

        val result = command.test(listOf("--clear-cache=all", argument))

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.statusCode)
        assertTrue(result.stderr.contains("Use --clear-cache without validation inputs"))
    }
}
