package alanna.cli.orchestrator

import alanna.cli.profiler.PipelinePhase
import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.TransformContext
import alanna.compose.parser.handlers.ComposableCallHandler
import alanna.compose.parser.handlers.ComposableHandlerRegistry
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.transform.PreDiffWarning
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.RuleIds
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaIngestionSource
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.target.FigmaTarget
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.UncheckedIOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Verifies end-to-end orchestration of Compose extraction, Figma ingestion, `:diff` conformance
 * evaluation, selective `--dump-ir` execution, and Fail-Fast error handling.
 */
@ExtendWith(PsiTestExtension::class)
class ValidationPipelineOrchestratorTest(private val psi: PsiTestEnvironment) {

    private lateinit var inMemoryCache: InMemoryFigmaCache
    private lateinit var ingestionService: FigmaIngestionService
    private lateinit var orchestrator: ValidationPipelineOrchestrator

    /**
     * Creates an orchestrator with an in-memory Figma cache, so no test calls the Figma API.
     */
    @BeforeEach
    fun setUp() {
        inMemoryCache = InMemoryFigmaCache()
        ingestionService = FigmaIngestionService(
            restClient = FigmaRestClient.create(token = "dummy_token"),
            diskCache = inMemoryCache,
            inMemoryCache = inMemoryCache
        )
        orchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService
        )
    }

    /**
     * Closes the ingestion service and its HTTP client.
     */
    @AfterEach
    fun tearDown() {
        ingestionService.close()
    }

    /**
     * Verifies that valid conforming Compose source and local Figma JSON targets produce
     * canonical IR trees and zero diff diagnostics.
     */
    @Test
    fun `validate returns Success with empty diagnostics for conforming Compose and Figma targets`(@TempDir tempDir: Path) {
        val composeFile = tempDir.resolve("ValidScreen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui

            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun ValidScreen() {
                Column {
                    Text("Welcome")
                }
            }
            """.trimIndent()
        )

        val figmaJsonFile = tempDir.resolve("figma_node.json")
        Files.writeString(
            figmaJsonFile,
            """
            {
              "name": "Test Screen",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "ScreenFrame",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL",
                    "itemSpacing": 16.0,
                    "children": [
                      {
                        "id": "1:3",
                        "name": "Title",
                        "type": "TEXT",
                        "characters": "Welcome"
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )

        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
        )

        val result = orchestrator.validate(request)

        val success = assertIs<ValidationResult.Success>(result)
        assertNotNull(success.composeIr)
        assertNotNull(success.figmaIr)
        assertTrue(success.diagnostics.isEmpty())
        assertNull(success.profile)
    }

    /**
     * Verifies that validate collects per-phase profiling metrics when profile = true
     * and omits them when profile = false (FR-18).
     */
    @Test
    fun `validate populates per-phase PipelineProfile when profile option is enabled`(@TempDir tempDir: Path) {
        val (composeFile, figmaJsonFile) = createTwoChildSpacingMismatchFixture(tempDir)
        val result = orchestrator.validate(
            ValidateRequest(
                sourcePath = composeFile,
                target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2"),
                options = IngestionOptions(profile = true)
            )
        )

        val success = assertIs<ValidationResult.Success>(result)
        val profile = assertNotNull(success.profile)
        assertEquals(FigmaIngestionSource.LOCAL_FILE, profile.ingestionSource)
        assertEquals(0L, profile.externalNetworkNanos)
        assertEquals(
            listOf(
                PipelinePhase.PSI_PARSE,
                PipelinePhase.COMPOSE_THEME,
                PipelinePhase.COMPOSE_IR,
                PipelinePhase.COMPOSE_PASSES,
                PipelinePhase.DESIGN_INGESTION,
                PipelinePhase.DESIGN_IR,
                PipelinePhase.DIFFING
            ),
            profile.phases.map { it.phase }
        )
    }

    /**
     * Verifies that dumpIr records only executed phases when profile = true and omits DIFFING (FR-18, FR-19).
     */
    @Test
    fun `dumpIr populates only executed phases when profile option is enabled`(@TempDir tempDir: Path) {
        val (composeFile, _) = createTwoChildSpacingMismatchFixture(tempDir)
        val result = orchestrator.dumpIr(
            DumpIrRequest(
                dumpTarget = DumpTarget.COMPOSE,
                sourcePath = composeFile,
                options = IngestionOptions(profile = true)
            )
        )

        val success = assertIs<DumpIrResult.Success>(result)
        val profile = assertNotNull(success.profile)
        assertEquals(
            listOf(
                PipelinePhase.PSI_PARSE,
                PipelinePhase.COMPOSE_THEME,
                PipelinePhase.COMPOSE_IR,
                PipelinePhase.COMPOSE_PASSES
            ),
            profile.phases.map { it.phase }
        )
    }

    /**
     * Verifies that validate executes the diff engine and reports SPACING_MISMATCH when
     * Compose inter-child spacing deviates from Figma beyond the configured tolerance.
     */
    @Test
    fun `validate runs diff engine and reports spacing mismatch beyond default tolerance`(@TempDir tempDir: Path) {
        val (composeFile, figmaJsonFile) = createTwoChildSpacingMismatchFixture(tempDir)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
        )

        val result = orchestrator.validate(request)

        val success = assertIs<ValidationResult.Success>(result)
        val mismatch = success.diagnostics.single()
        assertEquals(RuleIds.SPACING_MISMATCH, mismatch.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, mismatch.severity)
        assertEquals("16dp", mismatch.expected)
        assertEquals("8dp", mismatch.actual)
    }

    /**
     * Verifies that ValidateRequest toleranceDp suppresses spacing differences within the
     * user-specified dp tolerance threshold (FR-08).
     */
    @Test
    fun `validate honors custom toleranceDp from ValidateRequest`(@TempDir tempDir: Path) {
        val (composeFile, figmaJsonFile) = createTwoChildSpacingMismatchFixture(tempDir)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2"),
            toleranceDp = 8.0f
        )

        val result = orchestrator.validate(request)

        val success = assertIs<ValidationResult.Success>(result)
        assertTrue(success.diagnostics.isEmpty())
    }

    /**
     * Verifies that validate forwards pre-diff redundant Box and suggested dimension token
     * warnings into the diff diagnostics as WARNING severity findings (FR-13).
     */
    @Test
    fun `validate forwards pre-diff warnings into diff diagnostics`(@TempDir tempDir: Path) {
        val composeFile = tempDir.resolve("PreDiffScreen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun PreDiffScreen() {
                Box {
                    Column(verticalArrangement = Arrangement.spacedBy(AppTokens.spacing.medium)) {
                        Text("Hello")
                    }
                }
            }
            """.trimIndent()
        )
        val figmaJsonFile = tempDir.resolve("figma_single_text.json")
        Files.writeString(
            figmaJsonFile,
            """
            {
              "name": "Doc",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "Screen",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL",
                    "children": [
                      {
                        "id": "1:3",
                        "name": "Title",
                        "type": "TEXT",
                        "characters": "Hello"
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )

        val result = orchestrator.validate(
            ValidateRequest(
                sourcePath = composeFile,
                target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
            )
        )

        val success = assertIs<ValidationResult.Success>(result)
        assertEquals(
            listOf(
                RuleIds.REDUNDANT_BOX_WARNING,
                RuleIds.SUGGESTED_DIMENSION_TOKEN_WARNING
            ),
            success.diagnostics.map { it.ruleId }
        )
        assertTrue(success.diagnostics.all { it.severity == DiagnosticSeverity.WARNING })
    }

    /**
     * Verifies that dumpIr extracts canonical IR without invoking the diff engine (FR-19).
     */
    @Test
    fun `dumpIr skips diff engine execution`(@TempDir tempDir: Path) {
        val (composeFile, figmaJsonFile) = createTwoChildSpacingMismatchFixture(tempDir)
        val guardOrchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService,
            diffEngine = ConformanceDiffEngine { _, _, _ ->
                error("Diff engine must not run during dumpIr.")
            }
        )

        val result = guardOrchestrator.dumpIr(
            DumpIrRequest(
                dumpTarget = DumpTarget.ALL,
                sourcePath = composeFile,
                target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
            )
        )

        val success = assertIs<DumpIrResult.Success>(result)
        assertNotNull(success.composeIr)
        assertNotNull(success.figmaIr)
    }

    /**
     * Verifies that ValidateRequest rejects negative and non-finite toleranceDp values (Fail-Fast).
     */
    @ParameterizedTest(name = "ValidateRequest rejects invalid tolerance {0}")
    @ValueSource(floats = [-0.1f, -5.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY])
    fun `ValidateRequest rejects invalid toleranceDp values`(
        invalidTolerance: Float,
        @TempDir tempDir: Path
    ) {
        assertFailsWith<IllegalArgumentException> {
            ValidateRequest(
                sourcePath = tempDir.resolve("Screen.kt"),
                target = FigmaTarget.Remote(fileKey = "key", nodeId = "1:1"),
                toleranceDp = invalidTolerance
            )
        }
    }

    /**
     * Verifies that a missing Kotlin source file aborts execution early
     * with a [PipelineFailure.ConfigurationError].
     */
    @Test
    fun `validate returns ConfigurationError for missing source file`(@TempDir tempDir: Path) {
        val nonExistent = tempDir.resolve("NonExistent.kt")
        val request = ValidateRequest(
            sourcePath = nonExistent,
            target = FigmaTarget.Remote(fileKey = "key", nodeId = "1:1")
        )

        val result = orchestrator.validate(request)

        val failure = assertIs<PipelineFailure.ConfigurationError>(result)
        assertTrue(failure.message.contains("Kotlin source file not found"))
    }

    /**
     * Verifies that Kotlin syntax errors fail fast and return a [PipelineFailure.SourceError]
     * with precise source location without invoking Figma ingestion.
     */
    @Test
    fun `validate returns SourceError on syntax error`(@TempDir tempDir: Path) {
        val brokenFile = tempDir.resolve("BrokenSyntax.kt")
        Files.writeString(
            brokenFile,
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun BrokenSyntax( // Missing closing parenthesis and body
            """.trimIndent()
        )

        val request = ValidateRequest(
            sourcePath = brokenFile,
            target = FigmaTarget.Remote(fileKey = "nonExistentKey", nodeId = "1:1")
        )

        val result = orchestrator.validate(request)

        val failure = assertIs<PipelineFailure.SourceError>(result)
        assertNotNull(failure.location)
        assertEquals(brokenFile.toString(), failure.location.file)
        assertTrue(failure.message.contains("Kotlin syntax error"))
    }

    /**
     * Verifies that an exception in the comparison becomes an internal error that keeps the cause.
     */
    @Test
    fun `validate returns InternalError when the comparison fails`(@TempDir tempDir: Path) {
        val cause = IllegalStateException("boom")
        val failing = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService,
            diffEngine = ConformanceDiffEngine(nodePairEvaluator = { _, _, _ -> throw cause })
        )

        val failure = assertIs<PipelineFailure.InternalError>(failing.validate(simpleRequest(tempDir, "VERTICAL")))

        assertSame(cause, failure.cause)
        assertEquals("comparing the code with the design", failure.step)
    }

    /**
     * Verifies that an exception while the Compose code is read becomes an internal error.
     */
    @Test
    fun `validate returns InternalError when reading the code fails`(@TempDir tempDir: Path) {
        val closed = PsiEnvironmentManager().apply { close() }
        val failing = ValidationPipelineOrchestrator(environmentManager = closed, figmaIngestionService = ingestionService)

        val failure = assertIs<PipelineFailure.InternalError>(failing.validate(simpleRequest(tempDir, "VERTICAL")))

        assertEquals("reading the Compose code", failure.step)
    }

    /**
     * Verifies that a comparison that runs out of stack space becomes an internal error.
     */
    @Test
    fun `validate returns InternalError when the stack is full`(@TempDir tempDir: Path) {
        val failing = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService,
            diffEngine = ConformanceDiffEngine(nodePairEvaluator = { _, _, _ -> throw StackOverflowError() })
        )

        val failure = assertIs<PipelineFailure.InternalError>(failing.validate(simpleRequest(tempDir, "VERTICAL")))

        assertEquals("following deeply nested code or layers", failure.step)
    }

    /**
     * Verifies that an IR dump that runs out of stack space becomes an internal error that names the screen.
     */
    @Test
    fun `dumpIr returns InternalError when the stack is full`(@TempDir tempDir: Path) {
        val full = object : ComposableCallHandler {
            override val supportedCallees = setOf("Column")
            override fun handle(
                call: KtCallExpression, location: SourceLocation, context: TransformContext
            ): List<LayoutNode> = throw StackOverflowError()
        }
        val failing = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            composeTransformer = ComposeIrTransformer(ComposableHandlerRegistry(listOf(full))),
            figmaIngestionService = ingestionService
        )
        val request = simpleRequest(tempDir, "VERTICAL")

        val result = failing.dumpIr(DumpIrRequest(DumpTarget.COMPOSE, request.sourcePath, request.target))

        assertEquals(setOf(request.sourcePath), assertIs<PipelineFailure.InternalError>(result).watchedSourceFiles)
    }

    /**
     * Verifies that a folder that cannot be read is reported as a source error, not as an internal one.
     */
    @Test
    fun `validate returns SourceError when a folder cannot be read`(@TempDir tempDir: Path) {
        val unreadable = object : ComposableCallHandler {
            override val supportedCallees = setOf("Column")
            override fun handle(
                call: KtCallExpression, location: SourceLocation, context: TransformContext
            ): List<LayoutNode> = throw UncheckedIOException(AccessDeniedException("ui"))
        }
        val failing = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            composeTransformer = ComposeIrTransformer(ComposableHandlerRegistry(listOf(unreadable))),
            figmaIngestionService = ingestionService
        )

        val failure = assertIs<PipelineFailure.SourceError>(failing.validate(simpleRequest(tempDir, "VERTICAL")))

        assertContains(failure.message, "Failed to read a file that the screen uses")
    }

    /**
     * Verifies that a design without Auto Layout is still reported as a problem in the design.
     */
    @Test
    fun `validate returns FigmaError for a design without Auto Layout`(@TempDir tempDir: Path) {
        val failure = assertIs<PipelineFailure.FigmaError>(orchestrator.validate(simpleRequest(tempDir, "NONE")))

        assertContains(failure.message, "do not use AutoLayout")
    }

    /**
     * Verifies that a missing design file is still reported as a Figma error.
     */
    @Test
    fun `validate returns FigmaError for a missing design file`(@TempDir tempDir: Path) {
        val request = simpleRequest(tempDir, "VERTICAL")
        Files.delete(tempDir.resolve("design.json"))

        assertIs<PipelineFailure.FigmaError>(orchestrator.validate(request))
    }

    /**
     * Writes a screen and a design with one text each, and returns a request that compares them.
     *
     * @param layoutMode Auto Layout direction of the design frame, or `NONE`.
     */
    private fun simpleRequest(directory: Path, layoutMode: String): ValidateRequest {
        val screen = Files.writeString(directory.resolve("Screen.kt"), "@Composable\nfun Screen() { Column { Text(\"Hi\") } }")
        val text = """{ "id": "1:3", "name": "Title", "type": "TEXT", "characters": "Hi" }"""
        val frame = """{ "id": "1:2", "name": "Screen", "type": "FRAME", "layoutMode": "$layoutMode", "children": [$text] }"""
        val design = Files.writeString(
            directory.resolve("design.json"), """{ "name": "Doc", "nodes": { "1:2": { "document": $frame } } }"""
        )
        return ValidateRequest(sourcePath = screen, target = FigmaTarget.LocalFile(design, nodeId = "1:2"))
    }

    /**
     * Verifies that a source error lists the broken theme file, so watch mode can follow it.
     */
    @Test
    fun `source error lists the broken theme file for watch mode`(@TempDir tempDir: Path) {
        val screen = Files.writeString(tempDir.resolve("Screen.kt"), "@Composable\nfun Screen() {}")
        val shape = Files.createDirectories(tempDir.resolve("theme")).resolve("Shape.kt")
        Files.writeString(shape, "val AppShapes = Shapes(medium = (")

        val result = orchestrator.validate(
            ValidateRequest(sourcePath = screen, target = FigmaTarget.Remote(fileKey = "nonExistentKey", nodeId = "1:1"))
        )

        val failure = assertIs<PipelineFailure.SourceError>(result)
        assertTrue(shape.toAbsolutePath().normalize() in failure.watchedSourceFiles)
    }

    /**
     * Verifies that Kotlin source files containing no Composable functions
     * return a [PipelineFailure.SourceError].
     */
    @Test
    fun `validate returns SourceError when no Composable is present`(@TempDir tempDir: Path) {
        val noComposableFile = tempDir.resolve("NoComposable.kt")
        Files.writeString(
            noComposableFile,
            """
            package com.example.ui

            fun regularFunction() {
                println("No UI here")
            }
            """.trimIndent()
        )

        val request = ValidateRequest(
            sourcePath = noComposableFile,
            target = FigmaTarget.Remote(fileKey = "key", nodeId = "1:1")
        )

        val result = orchestrator.validate(request)

        val failure = assertIs<PipelineFailure.SourceError>(result)
        assertTrue(failure.message.contains("Failed to resolve target Composable"))
    }

    /**
     * Verifies that missing node IDs in local Figma JSON files return a [PipelineFailure.FigmaError].
     */
    @Test
    fun `validate returns FigmaError on missing node in JSON`(@TempDir tempDir: Path) {
        val composeFile = tempDir.resolve("Screen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun Screen() {
                Text("Hi")
            }
            """.trimIndent()
        )

        val emptyJson = tempDir.resolve("empty.json")
        Files.writeString(emptyJson, """{ "name": "Doc", "nodes": {} }""")

        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(emptyJson, nodeId = "99:99")
        )

        val result = orchestrator.validate(request)

        val failure = assertIs<PipelineFailure.FigmaError>(result)
        assertTrue(failure.message.contains("Node ID '99:99'"))
    }

    /**
     * Verifies that [DumpTarget] options restrict IR extraction exclusively to the requested targets.
     */
    @ParameterizedTest(name = "dumpIr respects DumpTarget.{0}")
    @EnumSource(DumpTarget::class)
    fun `dumpIr extracts requested IR trees according to DumpTarget`(
        dumpTarget: DumpTarget,
        @TempDir tempDir: Path
    ) {
        val composeFile = tempDir.resolve("Screen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun Screen() {
                Text("Content")
            }
            """.trimIndent()
        )

        val figmaJsonFile = tempDir.resolve("figma_node.json")
        Files.writeString(
            figmaJsonFile,
            """
            {
              "name": "Doc",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "Frame",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL"
                  }
                }
              }
            }
            """.trimIndent()
        )

        val figmaTarget = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
        val request = DumpIrRequest(
            dumpTarget = dumpTarget,
            sourcePath = if (dumpTarget == DumpTarget.DESIGN) null else composeFile,
            target = if (dumpTarget == DumpTarget.COMPOSE) null else figmaTarget
        )

        val result = orchestrator.dumpIr(request)

        val success = assertIs<DumpIrResult.Success>(result)
        when (dumpTarget) {
            DumpTarget.ALL -> {
                assertNotNull(success.composeIr)
                assertNotNull(success.figmaIr)
            }
            DumpTarget.COMPOSE -> {
                assertNotNull(success.composeIr)
                assertNull(success.figmaIr)
            }
            DumpTarget.DESIGN -> {
                assertNull(success.composeIr)
                assertNotNull(success.figmaIr)
            }
        }
    }

    /**
     * Verifies that the default orchestrator automatically inlines imported external composables
     * into the extracted Compose IR tree (FR-12).
     */
    @Test
    fun `dumpIr inlines imported external composable in Compose pipeline`(@TempDir tempDir: Path) {
        val componentsDir = tempDir.resolve("src/main/kotlin/com/example/ui/components")
        val featureDir = tempDir.resolve("src/main/kotlin/com/example/ui/feature")
        Files.createDirectories(componentsDir)
        Files.createDirectories(featureDir)

        Files.writeString(
            componentsDir.resolve("HeaderBanner.kt"),
            """
            package com.example.ui.components
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun HeaderBanner() {
                Text("Inlined Banner")
            }
            """.trimIndent()
        )

        val screenFile = featureDir.resolve("FeatureScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable
            import com.example.ui.components.HeaderBanner

            @Composable
            fun FeatureScreen() {
                Column {
                    HeaderBanner()
                }
            }
            """.trimIndent()
        )

        val result = orchestrator.dumpIr(
            DumpIrRequest(
                dumpTarget = DumpTarget.COMPOSE,
                sourcePath = screenFile,
                target = null
            )
        )

        val success = assertIs<DumpIrResult.Success>(result)
        val column = assertIs<ContainerNode>(success.composeIr)
        val inlinedText = assertIs<TextNode>(column.children.single())
        assertEquals("Inlined Banner", inlinedText.text)
    }

    /**
     * Verifies that pre-diff warnings from redundant Box flattening and unresolved suggested
     * spacing tokens are collected onto [DumpIrResult.Success.warnings].
     */
    @Test
    fun `dumpIr collects redundant Box and suggested dimension token warnings`(@TempDir tempDir: Path) {
        val composeFile = tempDir.resolve("WarningsScreen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun WarningsScreen() {
                Box {
                    Column(verticalArrangement = Arrangement.spacedBy(AppTokens.spacing.medium)) {
                        Text("Hello")
                    }
                }
            }
            """.trimIndent()
        )

        val result = orchestrator.dumpIr(
            DumpIrRequest(
                dumpTarget = DumpTarget.COMPOSE,
                sourcePath = composeFile,
                target = null
            )
        )

        val success = assertIs<DumpIrResult.Success>(result)
        assertEquals(2, success.warnings.size)
        val boxWarning = assertIs<PreDiffWarning.RedundantBoxWrapper>(success.warnings[0])
        assertEquals(10, boxWarning.sourceLocation.line)
        val tokenWarning = assertIs<PreDiffWarning.SuggestedDimensionToken>(success.warnings[1])
        assertEquals("medium", tokenWarning.tokenName)
        assertEquals(16f, tokenWarning.suggestedDp)
        assertEquals(11, tokenWarning.sourceLocation?.line)
    }

    /**
     * Writes a Compose screen and a Figma node whose spacing between two children differs.
     *
     * @return The Compose file path and the Figma JSON file path.
     */
    private fun createTwoChildSpacingMismatchFixture(tempDir: Path): Pair<Path, Path> {
        val composeFile = tempDir.resolve("SpacingScreen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun SpacingScreen() {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("One")
                    Text("Two")
                }
            }
            """.trimIndent()
        )

        val figmaJsonFile = tempDir.resolve("figma_spacing.json")
        Files.writeString(
            figmaJsonFile,
            """
            {
              "name": "Doc",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "ScreenColumn",
                    "type": "FRAME",
                    "layoutMode": "VERTICAL",
                    "itemSpacing": 16.0,
                    "children": [
                      {
                        "id": "1:3",
                        "name": "One",
                        "type": "TEXT",
                        "characters": "One"
                      },
                      {
                        "id": "1:4",
                        "name": "Two",
                        "type": "TEXT",
                        "characters": "Two"
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        return composeFile to figmaJsonFile
    }

    /**
     * Verifies that Figma system-UI overlays (`Status Bar`, `Home Indicator`) are pruned during
     * pipeline orchestration and that `Box(Modifier.align)` and `Box { Canvas; Column }` do not
     * trigger false `REDUNDANT_BOX_WARNING` diagnostics.
     */
    @Test
    fun `validate prunes Figma system-UI overlays and preserves intentional alignment and Canvas boxes`(
        @TempDir tempDir: Path
    ) {
        val composeFile = tempDir.resolve("SystemUiScreen.kt")
        Files.writeString(
            composeFile,
            """
            package com.example.ui
            import androidx.compose.foundation.Canvas
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.foundation.layout.WindowInsets
            import androidx.compose.foundation.layout.statusBars
            import androidx.compose.foundation.layout.windowInsetsTopHeight
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier

            @Composable
            fun SystemUiScreen() {
                Box {
                    Canvas(modifier = Modifier) {}
                    Column {
                        Spacer(modifier = Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                            Text("Menu")
                        }
                    }
                }
            }
            """.trimIndent()
        )
        val figmaJsonFile = tempDir.resolve("figma_system_ui.json")
        Files.writeString(
            figmaJsonFile,
            """
            {
              "name": "Doc",
              "nodes": {
                "1:2": {
                  "document": {
                    "id": "1:2",
                    "name": "Screen",
                    "type": "FRAME",
                    "children": [
                      {
                        "id": "1:10",
                        "name": "StatusBar / iPhone 13",
                        "type": "FRAME",
                        "children": [
                          { "id": "1:11", "name": "Time", "type": "TEXT", "characters": "9:41" }
                        ]
                      },
                      {
                        "id": "1:20",
                        "name": "Canvas",
                        "type": "RECTANGLE"
                      },
                      {
                        "id": "1:30",
                        "name": "Column",
                        "type": "FRAME",
                        "layoutMode": "VERTICAL",
                        "children": [
                          {
                            "id": "1:31",
                            "name": "MenuBox",
                            "type": "FRAME",
                            "children": [
                              { "id": "1:32", "name": "Menu", "type": "TEXT", "characters": "Menu" }
                            ]
                          }
                        ]
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )

        val result = orchestrator.validate(
            ValidateRequest(
                sourcePath = composeFile,
                target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
            )
        )

        val success = assertIs<ValidationResult.Success>(result)
        assertEquals(emptyList(), success.diagnostics)
    }
}
