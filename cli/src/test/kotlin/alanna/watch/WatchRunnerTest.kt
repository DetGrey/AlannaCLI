package alanna.watch

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.SourceLocation
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.report.ReportFormat
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.target.FigmaTarget
import alanna.orchestrator.DumpIrRequest
import alanna.orchestrator.DumpIrResult
import alanna.orchestrator.IngestionOptions
import alanna.orchestrator.PipelineFailure
import alanna.orchestrator.PipelineOrchestrator
import alanna.orchestrator.ValidateRequest
import alanna.orchestrator.ValidationPipelineOrchestrator
import alanna.orchestrator.ValidationResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalTime
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit and end-to-end integration tests for [WatchRunner] (FR-14, ADR-02).
 */
@ExtendWith(PsiTestExtension::class)
class WatchRunnerTest(private val psi: PsiTestEnvironment) {

    /**
     * Verifies fail-fast configuration validation when [WatchSessionConfig] receives a negative debounce window.
     */
    @Test
    fun `WatchSessionConfig rejects negative debounce window`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("Screen.kt")
        assertFailsWith<IllegalArgumentException> {
            WatchSessionConfig(
                request = ValidateRequest(
                    sourcePath = sourceFile,
                    target = FigmaTarget.Remote(fileKey = "fileKey", nodeId = "1:2")
                ),
                format = ReportFormat.TERMINAL,
                baseDir = tempDir,
                ansiEnabled = false,
                prettyPrintJson = false,
                debounceMs = -1L
            )
        }
    }

    /**
     * Verifies that ANSI terminal mode clears the screen on render and includes the status banner,
     * while `--no-color` / `NO_COLOR` mode omits ANSI escape codes in favor of a plain text separator.
     */
    @Test
    fun `terminal banner respects ansiEnabled toggle for terminal clearing`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("Screen.kt").also { Files.writeString(it, "fun Screen() {}") }
        val orchestrator = FakeWatchOrchestrator(
            outcomes = ArrayDeque(listOf(sampleSuccess(sourceFile), sampleSuccess(sourceFile)))
        )

        val ansiOut = mutableListOf<String>()
        val ansiRunner = createRunner(
            tempDir = tempDir,
            sourceFile = sourceFile,
            format = ReportFormat.TERMINAL,
            ansiEnabled = true,
            orchestrator = orchestrator,
            out = { ansiOut += it },
            err = {}
        )
        ansiRunner.runValidationCycle(isInitialRun = true)
        assertTrue(ansiOut.first().startsWith(WatchRunner.ANSI_CLEAR_SCREEN))
        assertTrue(ansiOut.first().contains("[12:34:56] Watching Screen.kt"))

        val plainOut = mutableListOf<String>()
        val plainRunner = createRunner(
            tempDir = tempDir,
            sourceFile = sourceFile,
            format = ReportFormat.TERMINAL,
            ansiEnabled = false,
            orchestrator = orchestrator,
            out = { plainOut += it },
            err = {}
        )
        plainRunner.runValidationCycle(isInitialRun = false)
        assertFalse(plainOut.first().contains("\u001B["))
        assertTrue(plainOut.first().contains("--- [12:34:56] Watching Screen.kt"))
    }

    /**
     * Verifies that a late notice redraws the last report and stays below the next watch header.
     */
    @Test
    fun `keeps an update notice below the ANSI watch header across redraws`(@TempDir tempDir: Path) {
        val sourceFile = Files.writeString(tempDir.resolve("Screen.kt"), "fun Screen() {}")
        val orchestrator = FakeWatchOrchestrator(
            outcomes = ArrayDeque(listOf(sampleSuccess(sourceFile), sampleSuccess(sourceFile)))
        )
        val output = mutableListOf<String>()
        val notice = "Alanna 0.2.3 is available."
        createRunner(
            tempDir, sourceFile, ReportFormat.TERMINAL, ansiEnabled = true, orchestrator = orchestrator,
            out = { output += it }, err = { output += it }
        ).use { runner ->
            runner.runValidationCycle(isInitialRun = true)
            val (header, report) = output.toList()
            val expectedFrame = listOf(header, notice, report)

            runner.showUpdateNotice(notice)
            assertEquals(expectedFrame, output.drop(2))
            assertEquals(1, orchestrator.recordedRequests.size, "Redrawing must not revalidate the file.")

            runner.runValidationCycle(isInitialRun = false)
            assertEquals(expectedFrame, output.takeLast(3))
        }
    }

    /**
     * Verifies that plain terminals append a late notice only once and keep previous reports intact.
     */
    @Test
    fun `prints an update notice once when watch keeps terminal history`(@TempDir tempDir: Path) {
        val sourceFile = Files.writeString(tempDir.resolve("Screen.kt"), "fun Screen() {}")
        val orchestrator = FakeWatchOrchestrator(
            outcomes = ArrayDeque(listOf(sampleSuccess(sourceFile), sampleSuccess(sourceFile)))
        )
        val output = mutableListOf<String>()
        val notice = "Alanna 0.2.3 is available."
        createRunner(
            tempDir, sourceFile, ReportFormat.TERMINAL, ansiEnabled = false, orchestrator = orchestrator,
            out = { output += it }, err = { output += it }
        ).use { runner ->
            runner.runValidationCycle(isInitialRun = true)
            val (header, report) = output.toList()
            runner.showUpdateNotice(notice)
            runner.runValidationCycle(isInitialRun = false)

            assertEquals(listOf(header, report, notice, header, report), output)
        }
    }

    /**
     * Verifies that `--watch --json` writes clean parseable JSON to `out` without terminal-clear
     * escapes or banners, while routing failure/status notices to `err`.
     */
    @Test
    fun `json watch mode emits clean JSON to stdout without clear codes`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("Screen.kt").also { Files.writeString(it, "fun Screen() {}") }
        val orchestrator = FakeWatchOrchestrator(
            outcomes = ArrayDeque(
                listOf(
                    sampleSuccess(sourceFile),
                    PipelineFailure.SourceError("Syntax error", SourceLocation(sourceFile.toString(), 4, 5))
                )
            )
        )
        val stdoutLines = mutableListOf<String>()
        val stderrLines = mutableListOf<String>()
        val runner = createRunner(
            tempDir = tempDir,
            sourceFile = sourceFile,
            format = ReportFormat.JSON,
            ansiEnabled = false,
            orchestrator = orchestrator,
            out = { stdoutLines += it },
            err = { stderrLines += it }
        )

        runner.runValidationCycle(isInitialRun = true)
        assertEquals(1, stdoutLines.size)
        assertFalse(stdoutLines.single().contains(WatchRunner.ANSI_CLEAR_SCREEN))
        val parsed = Json.parseToJsonElement(stdoutLines.single()).jsonObject
        assertEquals("fail", parsed["status"]?.jsonPrimitive?.content)

        runner.runValidationCycle(isInitialRun = false)
        assertEquals(1, stdoutLines.size, "Error status must go to stderr rather than polluting JSON stdout.")
        val parsedErr = Json.parseToJsonElement(stderrLines.single()).jsonObject
        assertEquals("error", parsedErr["status"]?.jsonPrimitive?.content)
    }

    /**
     * Verifies that `--refresh` is preserved only on the initial startup cycle and forced to
     * `false` on subsequent file-save cycles (ADR-03 rate-limit protection).
     */
    @Test
    fun `initial run honors refresh flag while subsequent cycles disable refresh`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("Screen.kt").also { Files.writeString(it, "fun Screen() {}") }
        val orchestrator = FakeWatchOrchestrator(
            outcomes = ArrayDeque(listOf(sampleSuccess(sourceFile), sampleSuccess(sourceFile)))
        )
        val runner = createRunner(
            tempDir = tempDir,
            sourceFile = sourceFile,
            format = ReportFormat.TERMINAL,
            ansiEnabled = false,
            refresh = true,
            orchestrator = orchestrator,
            out = {},
            err = {}
        )

        runner.runValidationCycle(isInitialRun = true)
        runner.runValidationCycle(isInitialRun = false)

        assertEquals(listOf(true, false), orchestrator.recordedRequests.map { it.options.refresh })
    }

    /**
     * Verifies that temporary deletion of the watched Kotlin file produces a non-crashing pause
     * message and recovers automatically when the file reappears.
     */
    @Test
    fun `handles temporarily deleted target file without crashing and resumes on recreation`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("Screen.kt").also { Files.writeString(it, "fun Screen() {}") }
        val orchestrator = FakeWatchOrchestrator(outcomes = ArrayDeque(listOf(sampleSuccess(sourceFile))))
        val stdoutLines = mutableListOf<String>()
        val stderrLines = mutableListOf<String>()
        val runner = createRunner(
            tempDir = tempDir,
            sourceFile = sourceFile,
            format = ReportFormat.TERMINAL,
            ansiEnabled = false,
            orchestrator = orchestrator,
            out = { stdoutLines += it },
            err = { stderrLines += it }
        )

        Files.delete(sourceFile)
        runner.runValidationCycle(isInitialRun = false)
        assertTrue(stderrLines.any { it.contains("deleted or renamed; pausing validation") })
        assertTrue(orchestrator.invalidatedPaths.contains(sourceFile))

        Files.writeString(sourceFile, "fun Screen() {}")
        runner.runValidationCycle(isInitialRun = false)
        assertTrue(stdoutLines.any { it.contains("SPACING_MISMATCH") })
    }

    /**
     * End-to-end integration test verifying that saving a modified `.kt` file through Java NIO
     * triggers debounced in-memory revalidation with updated diagnostics inside [WatchRunner].
     */
    @Test
    fun `watch start performs initial validation and revalidates edited file via Java NIO`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("WatchScreen.kt")
        Files.writeString(
            sourceFile,
            """
            package com.example.watch
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun WatchScreen() {
                Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Text("A")
                    Text("B")
                }
            }
            """.trimIndent()
        )
        val figmaFile = tempDir.resolve("figma.json")
        Files.writeString(
            figmaFile,
            """
            {
              "name": "WatchDoc",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "Root",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL",
                    "itemSpacing": 8.0,
                    "children": [
                      {"id": "1:3", "name": "A", "type": "TEXT", "characters": "A"},
                      {"id": "1:4", "name": "B", "type": "TEXT", "characters": "B"}
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )

        val ingestionService = FigmaIngestionService(
            restClient = FigmaRestClient.create(token = "dummy_token"),
            diskCache = InMemoryFigmaCache(),
            inMemoryCache = InMemoryFigmaCache()
        )
        val orchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            enableInMemoryCache = true,
            figmaIngestionService = ingestionService
        )
        val outputs = Collections.synchronizedList(mutableListOf<String>())
        val initialReady = CountDownLatch(1)
        val revalidatedOk = CountDownLatch(1)

        val runner = WatchRunner(
            config = WatchSessionConfig(
                request = ValidateRequest(
                    sourcePath = sourceFile,
                    target = FigmaTarget.LocalFile(figmaFile, nodeId = "1:2")
                ),
                format = ReportFormat.JSON,
                baseDir = tempDir,
                ansiEnabled = false,
                prettyPrintJson = false,
                debounceMs = 40L
            ),
            orchestrator = orchestrator,
            out = { line ->
                outputs += line
                if (line.contains("\"status\":\"fail\"")) {
                    initialReady.countDown()
                }
                if (line.contains("\"status\":\"ok\"")) {
                    revalidatedOk.countDown()
                }
            },
            err = {},
            watcher = FileSystemWatcher(
                primarySourceFile = sourceFile,
                watchedLocalFigmaFile = figmaFile,
                pollTimeoutMs = 30L
            )
        )

        val thread = Thread({ runner.start() }, "TestWatchRunnerE2E").apply { isDaemon = true }
        try {
            thread.start()
            assertTrue(initialReady.await(5, TimeUnit.SECONDS), "Initial JSON failure output expected.")

            // Fix spacing from 24.dp -> 8.dp on disk and await revalidation.
            Files.writeString(sourceFile, Files.readString(sourceFile).replace("24.dp", "8.dp"))
            assertTrue(revalidatedOk.await(5, TimeUnit.SECONDS), "Revalidation OK JSON expected after edit.")
        } finally {
            runner.stop()
            thread.join(2_000L)
            orchestrator.close()
        }
    }

    private fun createRunner(
        tempDir: Path,
        sourceFile: Path,
        format: ReportFormat,
        ansiEnabled: Boolean,
        refresh: Boolean = false,
        orchestrator: PipelineOrchestrator,
        out: (String) -> Unit,
        err: (String) -> Unit
    ): WatchRunner = WatchRunner(
        config = WatchSessionConfig(
            request = ValidateRequest(
                sourcePath = sourceFile,
                target = FigmaTarget.Remote(fileKey = "fileKey", nodeId = "1:2"),
                options = IngestionOptions(refresh = refresh)
            ),
            format = format,
            baseDir = tempDir,
            ansiEnabled = ansiEnabled,
            prettyPrintJson = false,
            debounceMs = 20L
        ),
        orchestrator = orchestrator,
        out = out,
        err = err,
        watcher = FileSystemWatcher(primarySourceFile = sourceFile, pollTimeoutMs = 30L),
        timeProvider = { LocalTime.of(12, 34, 56) }
    )

    private fun sampleSuccess(sourceFile: Path): ValidationResult.Success {
        val dummyNode = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        return ValidationResult.Success(
            diagnostics = listOf(
                LayoutDiagnostic(
                    ruleId = "SPACING_MISMATCH",
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected 8dp spacing, found 16dp",
                    expected = "8dp",
                    actual = "16dp",
                    sourceLocation = SourceLocation(sourceFile.toString(), 10, 5),
                    figmaNodeId = "1:2",
                    figmaNodeName = "Root"
                )
            ),
            composeIr = dummyNode,
            figmaIr = dummyNode,
            watchedSourceFiles = setOf(sourceFile)
        )
    }

    private class FakeWatchOrchestrator(
        private val outcomes: ArrayDeque<ValidationResult>
    ) : PipelineOrchestrator {
        val recordedRequests = mutableListOf<ValidateRequest>()
        val invalidatedPaths = mutableListOf<Path>()

        override fun validate(request: ValidateRequest): ValidationResult {
            recordedRequests += request
            return outcomes.removeFirst()
        }

        override fun dumpIr(request: DumpIrRequest): DumpIrResult {
            error("dumpIr not expected in WatchRunnerTest")
        }

        override fun invalidateSourceCache(path: Path) {
            invalidatedPaths.add(path)
        }

        override fun close() = Unit
    }
}
