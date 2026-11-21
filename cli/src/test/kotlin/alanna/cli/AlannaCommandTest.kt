package alanna.cli

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.figma.target.FigmaTarget
import alanna.orchestrator.DumpTarget
import alanna.orchestrator.PipelineOrchestrator
import alanna.orchestrator.PipelineResult
import alanna.orchestrator.ValidationConfig
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.PrintMessage
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [AlannaCommand], verifying CLI argument parsing, flags, and error codes.
 */
class AlannaCommandTest {

    private class RecordingOrchestrator(
        val stubResult: PipelineResult = PipelineResult.Success(
            composeIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL)),
            figmaIr = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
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

    /**
     * Checks that positional arguments are parsed into Kotlin source path and Figma target URL.
     */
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

    /**
     * Checks that explicit named options override or specify source, url, refresh, and no-cache flags.
     */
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

    /**
     * Checks that --file and --node-id flags allow manual parameter specification.
     */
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

    /**
     * Checks that UsageError is thrown when source file argument is missing.
     */
    @Test
    @DisplayName("throws UsageError when source file argument is missing")
    fun `throws UsageError when source is missing`() {
        val command = AlannaCommand()

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("-u", "https://www.figma.com/design/key123/Doc?node-id=1-65"))
        }
        assertTrue(exception.message?.contains("Missing Kotlin source file") == true)
    }

    /**
     * Checks that UsageError is thrown when Figma design target is missing.
     */
    @Test
    @DisplayName("throws UsageError when Figma target is missing")
    fun `throws UsageError when Figma target is missing`() {
        val command = AlannaCommand()

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("Screen.kt"))
        }
        assertTrue(exception.message?.contains("Missing Figma design target") == true)
    }

    /**
     * Checks that ProgramResult with status code 1 is thrown on pipeline error results.
     */
    @ParameterizedTest(name = "throws ProgramResult(1) when pipeline returns {0}")
    @MethodSource("pipelineErrorCases")
    @DisplayName("throws ProgramResult(1) when pipeline returns an error result")
    fun `throws ProgramResult 1 on pipeline errors`(
        @Suppress("UNUSED_PARAMETER") caseName: String,
        stubResult: PipelineResult
    ) {
        val errorOrchestrator = RecordingOrchestrator(stubResult = stubResult)
        val command = AlannaCommand(orchestratorFactory = { errorOrchestrator })

        val result = assertFailsWith<ProgramResult> {
            command.parse(listOf("Screen.kt", "https://www.figma.com/design/key/Doc?node-id=1-65"))
        }
        assertEquals(1, result.statusCode)
    }

    /**
     * Checks that --version flag outputs the current semantic version.
     */
    @Test
    @DisplayName("parses --version flag and prints current version")
    fun `parses version flag and prints current version`() {
        val command = AlannaCommand()
        val exception = assertFailsWith<PrintMessage> {
            command.parse(listOf("--version"))
        }
        assertEquals(exception.message?.contains(AlannaVersion.CURRENT), true)
    }

    /**
     * Checks that --help flag outputs usage documentation and exits.
     */
    @Test
    @DisplayName("parses --help flag and prints usage instructions")
    fun `parses help flag and prints usage instructions`() {
        val command = AlannaCommand()
        assertFailsWith<PrintHelpMessage> {
            command.parse(listOf("--help"))
        }
        val help = assertNotNull(command.getFormattedHelp())
        assertTrue(help.contains("Usage:"))
    }

    /**
     * Checks that --dump-ir variants correctly configure DumpTarget and selective arguments.
     */
    @ParameterizedTest
    @MethodSource("dumpIrArgumentCases")
    @DisplayName("parses --dump-ir variants with correct DumpTarget and selective arguments")
    fun `parses dump-ir variants correctly`(
        args: List<String>,
        expectedDumpTarget: DumpTarget,
        expectSource: Boolean,
        expectFigmaTarget: Boolean
    ) {
        var capturedOrchestrator: RecordingOrchestrator? = null
        val command = AlannaCommand(orchestratorFactory = {
            RecordingOrchestrator().also { capturedOrchestrator = it }
        })

        command.parse(args)

        val config = capturedOrchestrator?.recordedConfig
        assertNotNull(config)
        assertEquals(expectedDumpTarget, config.dumpTarget)
        if (expectSource) {
            assertEquals(Path.of("Screen.kt"), config.sourcePath)
        } else {
            assertEquals(null, config.sourcePath)
        }
        if (expectFigmaTarget) {
            assertNotNull(config.target)
        } else {
            assertEquals(null, config.target)
        }
    }

    /**
     * Checks that selective --dump-ir flag throws UsageError when required target argument is missing.
     */
    @ParameterizedTest
    @CsvSource(
        "--dump-ir=compose, Missing Kotlin source file",
        "--dump-ir=figma, Missing Figma design target"
    )
    @DisplayName("throws UsageError when selective --dump-ir target is missing required argument")
    fun `throws UsageError when required argument for dump-ir target is missing`(
        flag: String,
        expectedErrorSubstring: String
    ) {
        val command = AlannaCommand()

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf(flag))
        }
        assertEquals(exception.message?.contains(expectedErrorSubstring), true)
    }

    /**
     * Checks that invalid --dump-ir target values trigger a UsageError.
     */
    @Test
    @DisplayName("throws UsageError on invalid --dump-ir target value")
    fun `throws UsageError on invalid dump-ir target value`() {
        val command = AlannaCommand()

        val exception = assertFailsWith<UsageError> {
            command.parse(listOf("Screen.kt", "figma.json", "--dump-ir=unknown"))
        }
        assertEquals(exception.message?.contains("Invalid --dump-ir target"), true)
    }

    /**
     * Checks that verbose flags (-v and --verbose) correctly enable verbose logging.
     */
    @Test
    @DisplayName("parses -v and --verbose flags correctly")
    fun `parses verbose flags correctly`() {
        val command = AlannaCommand(orchestratorFactory = { RecordingOrchestrator() })
        command.parse(listOf("Screen.kt", "figma.json", "--verbose"))
        assertEquals(true, command.verboseOption)

        val commandShort = AlannaCommand(orchestratorFactory = { RecordingOrchestrator() })
        commandShort.parse(listOf("Screen.kt", "figma.json", "-v"))
        assertEquals(true, commandShort.verboseOption)
    }

    companion object {
        @JvmStatic
        fun pipelineErrorCases(): Stream<Arguments> = Stream.of(
            Arguments.of("SourceError", PipelineResult.SourceError(message = "Unresolved composable")),
            Arguments.of("FigmaError", PipelineResult.FigmaError(message = "401 Unauthorized")),
            Arguments.of("ConfigurationError", PipelineResult.ConfigurationError(message = "Source file does not exist"))
        )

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
}
