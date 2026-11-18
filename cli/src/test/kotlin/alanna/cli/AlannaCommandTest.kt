package alanna.cli

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.figma.target.FigmaTarget
import alanna.orchestrator.PipelineOrchestrator
import alanna.orchestrator.PipelineResult
import alanna.orchestrator.ValidationConfig
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AlannaCommandTest {

    private class RecordingOrchestrator(
        val stubResult: PipelineResult = PipelineResult.Success(
            composeIr = ContainerNode(direction = LayoutDirection.VERTICAL),
            figmaIr = ContainerNode(direction = LayoutDirection.VERTICAL)
        )
    ) : PipelineOrchestrator {
        var recordedConfig: ValidationConfig? = null
        var isClosed = false

        override fun execute(config: ValidationConfig): PipelineResult {
            recordedConfig = config
            return stubResult
        }

        override fun close() {
            isClosed = true
        }
    }

    @Test
    @DisplayName("parses positional arguments for source and Figma URL")
    fun `parses positional arguments correctly`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(orchestratorFactory = {
            RecordingOrchestrator().also { capturedOrchestrator = it }
        })

        command.parse(listOf("Screen.kt", "https://www.figma.com/design/testKey/Doc?node-id=1-65"))

        val orchestrator = capturedOrchestrator
        assertNotNull(orchestrator)
        val config = orchestrator.recordedConfig
        assertNotNull(config)
        assertEquals(Path.of("Screen.kt"), config.sourcePath)
        val target = assertIs<FigmaTarget.Remote>(config.target)
        assertEquals("testKey", target.fileKey)
        assertEquals("1:65", target.nodeId)
        assertTrue(orchestrator.isClosed)
    }

    @Test
    @DisplayName("parses explicit named flags for source, url, refresh and no-cache")
    fun `parses explicit named flags correctly`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(orchestratorFactory = {
            RecordingOrchestrator().also { capturedOrchestrator = it }
        })

        command.parse(
            listOf(
                "-s", "app/MyScreen.kt",
                "-u", "https://www.figma.com/design/key123/Doc?node-id=4-20",
                "-c", "CustomScreen",
                "--refresh",
                "--no-cache",
                "-t", "test_token_xyz"
            )
        )

        val config = capturedOrchestrator?.recordedConfig
        assertNotNull(config)
        assertEquals(Path.of("app/MyScreen.kt"), config.sourcePath)
        assertEquals("CustomScreen", config.composableName)
        assertEquals(true, config.refresh)
        assertEquals(true, config.noCache)
        assertEquals("test_token_xyz", config.token)
        val target = assertIs<FigmaTarget.Remote>(config.target)
        assertEquals("key123", target.fileKey)
        assertEquals("4:20", target.nodeId)
    }

    @Test
    @DisplayName("parses file and node-id flags for manual parameter specification")
    fun `parses file and node-id flags`() {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(orchestratorFactory = {
            RecordingOrchestrator().also { capturedOrchestrator = it }
        })

        command.parse(
            listOf(
                "--source", "Screen.kt",
                "--file", "fileKeyAbc",
                "--node-id", "10-20"
            )
        )

        val config = capturedOrchestrator?.recordedConfig
        assertNotNull(config)
        val target = assertIs<FigmaTarget.Remote>(config.target)
        assertEquals("fileKeyAbc", target.fileKey)
        assertEquals("10:20", target.nodeId)
    }

    @Test
    @DisplayName("throws UsageError when source file argument is missing")
    fun `throws UsageError when source is missing`() {
        val command = AlannaCommand()

        val exception = assertThrows<UsageError> {
            command.parse(listOf("-u", "https://www.figma.com/design/key123/Doc?node-id=1-65"))
        }
        assertTrue(exception.message?.contains("Missing Kotlin source file") == true)
    }

    @Test
    @DisplayName("throws UsageError when Figma target is missing")
    fun `throws UsageError when Figma target is missing`() {
        val command = AlannaCommand()

        val exception = assertThrows<UsageError> {
            command.parse(listOf("Screen.kt"))
        }
        assertTrue(exception.message?.contains("Missing Figma design target") == true)
    }

    @Test
    @DisplayName("throws ProgramResult(1) when pipeline returns SourceError")
    fun `throws ProgramResult 1 on SourceError`() {
        val errorOrchestrator = RecordingOrchestrator(
            stubResult = PipelineResult.SourceError(message = "Unresolved composable")
        )
        val command = AlannaCommand(orchestratorFactory = { errorOrchestrator })

        val result = assertThrows<ProgramResult> {
            command.parse(listOf("Screen.kt", "https://www.figma.com/design/key/Doc?node-id=1-65"))
        }
        assertEquals(1, result.statusCode)
    }

    @Test
    @DisplayName("throws ProgramResult(1) when pipeline returns FigmaError")
    fun `throws ProgramResult 1 on FigmaError`() {
        val errorOrchestrator = RecordingOrchestrator(
            stubResult = PipelineResult.FigmaError(message = "401 Unauthorized")
        )
        val command = AlannaCommand(orchestratorFactory = { errorOrchestrator })

        val result = assertThrows<ProgramResult> {
            command.parse(listOf("Screen.kt", "https://www.figma.com/design/key/Doc?node-id=1-65"))
        }
        assertEquals(1, result.statusCode)
    }

    @Test
    @DisplayName("throws ProgramResult(1) when pipeline returns ConfigurationError")
    fun `throws ProgramResult 1 on ConfigurationError`() {
        val errorOrchestrator = RecordingOrchestrator(
            stubResult = PipelineResult.ConfigurationError(message = "Source file does not exist")
        )
        val command = AlannaCommand(orchestratorFactory = { errorOrchestrator })

        val result = assertThrows<ProgramResult> {
            command.parse(listOf("Screen.kt", "https://www.figma.com/design/key/Doc?node-id=1-65"))
        }
        assertEquals(1, result.statusCode)
    }
}
