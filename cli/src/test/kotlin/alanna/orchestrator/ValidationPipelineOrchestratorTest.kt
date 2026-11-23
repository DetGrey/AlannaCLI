package alanna.orchestrator

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.TextNode
import alanna.core.ir.transform.PreDiffWarning
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.InMemoryFigmaCache
import alanna.figma.target.FigmaTarget
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies end-to-end orchestration of Compose and Figma ingestion pipelines,
 * error handling, and target filtering.
 */
@ExtendWith(PsiTestExtension::class)
class ValidationPipelineOrchestratorTest(private val psi: PsiTestEnvironment) {

    private lateinit var inMemoryCache: InMemoryFigmaCache
    private lateinit var ingestionService: FigmaIngestionService
    private lateinit var orchestrator: ValidationPipelineOrchestrator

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

    @AfterEach
    fun tearDown() {
        ingestionService.close()
    }

    /**
     * Verifies that valid Compose source and local Figma JSON targets produce
     * both canonical Compose and Figma IR representations.
     */
    @Test
    @DisplayName("execute successfully generates canonical IR for valid Compose source and local Figma JSON")
    fun `execute returns Success for valid Compose and Figma targets`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(figmaJsonFile, nodeId = "1:2")
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.Success>(result)
        assertNotNull(result.composeIr)
        assertNotNull(result.figmaIr)
    }

    /**
     * Verifies that a missing Kotlin source file aborts execution early
     * with a [PipelineResult.ConfigurationError].
     */
    @Test
    @DisplayName("execute returns ConfigurationError when source file does not exist")
    fun `execute returns ConfigurationError for missing source file`(@TempDir tempDir: Path) {
        val nonExistent = tempDir.resolve("NonExistent.kt")
        val config = ValidationConfig(
            sourcePath = nonExistent,
            target = FigmaTarget.Remote(fileKey = "key", nodeId = "1:1")
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.ConfigurationError>(result)
        assertTrue(result.message.contains("Kotlin source file not found"))
    }

    /**
     * Verifies that Kotlin syntax errors fail fast and return a [PipelineResult.SourceError]
     * with precise source location without invoking Figma ingestion.
     */
    @Test
    @DisplayName("execute fails fast on Kotlin syntax error and does not invoke Figma ingestion")
    fun `execute returns SourceError on syntax error`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = brokenFile,
            target = FigmaTarget.Remote(fileKey = "nonExistentKey", nodeId = "1:1")
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.SourceError>(result)
        assertNotNull(result.location)
        assertEquals(brokenFile.toString(), result.location.file)
        assertTrue(result.message.contains("Kotlin syntax error"))
    }

    /**
     * Verifies that Kotlin source files containing no Composable functions
     * return a [PipelineResult.SourceError].
     */
    @Test
    @DisplayName("execute returns SourceError when no Composable function is found")
    fun `execute returns SourceError when no Composable is present`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = noComposableFile,
            target = FigmaTarget.Remote(fileKey = "key", nodeId = "1:1")
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.SourceError>(result)
        assertTrue(result.message.contains("Failed to resolve target Composable"))
    }

    /**
     * Verifies that missing node IDs in local Figma JSON files return a [PipelineResult.FigmaError].
     */
    @Test
    @DisplayName("execute returns FigmaError when target node is missing in local JSON")
    fun `execute returns FigmaError on missing node in JSON`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = composeFile,
            target = FigmaTarget.LocalFile(emptyJson, nodeId = "99:99")
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.FigmaError>(result)
        assertTrue(result.message.contains("Node ID '99:99'"))
    }

    /**
     * Verifies that [DumpTarget] options restrict IR extraction exclusively to the requested targets.
     */
    @ParameterizedTest
    @EnumSource(DumpTarget::class)
    @DisplayName("execute respects DumpTarget by extracting only requested canonical IR trees")
    fun `execute extracts requested IR trees according to DumpTarget`(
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

        val config = ValidationConfig(
            sourcePath = if (dumpTarget == DumpTarget.FIGMA) null else composeFile,
            target = if (dumpTarget == DumpTarget.COMPOSE) null else figmaTarget,
            dumpTarget = dumpTarget
        )

        val result = orchestrator.execute(config)

        assertIs<PipelineResult.Success>(result)
        when (dumpTarget) {
            DumpTarget.ALL -> {
                assertNotNull(result.composeIr)
                assertNotNull(result.figmaIr)
            }
            DumpTarget.COMPOSE -> {
                assertNotNull(result.composeIr)
                assertNull(result.figmaIr)
            }
            DumpTarget.FIGMA -> {
                assertNull(result.composeIr)
                assertNotNull(result.figmaIr)
            }
        }
    }

    /**
     * Verifies that the default orchestrator automatically inlines imported external composables
     * into the extracted Compose IR tree (FR-12).
     */
    @Test
    @DisplayName("execute automatically inlines imported external composables in Compose IR")
    fun `execute inlines imported external composable in Compose pipeline`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = screenFile,
            target = null,
            dumpTarget = DumpTarget.COMPOSE
        )

        val result = orchestrator.execute(config)

        val success = assertIs<PipelineResult.Success>(result)
        val column = assertIs<ContainerNode>(success.composeIr)
        val inlinedText = assertIs<TextNode>(column.children.single())
        assertEquals("Inlined Banner", inlinedText.text)
    }

    /**
     * Verifies that pre-diff warnings from redundant Box flattening and unresolved suggested
     * spacing tokens are collected onto [PipelineResult.Success.warnings].
     */
    @Test
    @DisplayName("execute collects redundant Box and suggested dimension token pre-diff warnings")
    fun `execute collects redundant Box and suggested dimension token warnings`(@TempDir tempDir: Path) {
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

        val config = ValidationConfig(
            sourcePath = composeFile,
            target = null,
            dumpTarget = DumpTarget.COMPOSE
        )

        val result = orchestrator.execute(config)

        val success = assertIs<PipelineResult.Success>(result)
        assertEquals(2, success.warnings.size)
        val boxWarning = assertIs<PreDiffWarning.RedundantBoxWrapper>(success.warnings[0])
        assertEquals(10, boxWarning.sourceLocation.line)
        val tokenWarning = assertIs<PreDiffWarning.SuggestedDimensionToken>(success.warnings[1])
        assertEquals("medium", tokenWarning.tokenName)
        assertEquals(16f, tokenWarning.suggestedDp)
        assertEquals(11, tokenWarning.sourceLocation?.line)
    }
}
