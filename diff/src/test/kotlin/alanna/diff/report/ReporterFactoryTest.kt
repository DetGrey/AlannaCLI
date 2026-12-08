package alanna.diff.report

import alanna.core.ir.SourceLocation
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [ReportFormat], [ReporterConfig], and [ReporterFactory], verifying CLI format
 * parsing, fail-fast errors on unsupported formats, and strategy instantiation (ADR-02, FR-10, FR-11).
 */
class ReporterFactoryTest {

    private val baseDir = Path.of("project-root").toAbsolutePath()

    /**
     * Verifies that ReportFormat.fromCliName parses supported CLI names case-insensitively with trimming.
     */
    @ParameterizedTest(name = "parses raw format ''{0}'' as {1}")
    @CsvSource(
        "terminal, TERMINAL",
        "TERMINAL, TERMINAL",
        "' terminal ', TERMINAL",
        "json, JSON",
        "Json, JSON",
        "' JSON ', JSON"
    )
    fun `parses valid CLI format names case-insensitively`(
        rawFormat: String,
        expectedFormat: ReportFormat
    ) {
        assertEquals(expectedFormat, ReportFormat.fromCliName(rawFormat))
    }

    /**
     * Verifies that unsupported or blank CLI format names fail fast with supported format hints.
     */
    @ParameterizedTest(name = "rejects unsupported CLI format ''{0}''")
    @ValueSource(strings = ["", "   ", "xml", "sarif", "yaml"])
    fun `rejects unsupported or blank CLI format names`(invalidFormat: String) {
        val error = assertFailsWith<IllegalArgumentException> {
            ReportFormat.fromCliName(invalidFormat)
        }
        val message = error.message.orEmpty()
        assertTrue(message.contains("terminal"))
        assertTrue(message.contains("json"))
    }

    /**
     * Verifies that ReporterConfig.Terminal instantiates TerminalConsoleReporter and honors ansiEnabled and baseDir.
     */
    @Test
    fun `creates TerminalConsoleReporter honoring ansiEnabled and baseDir`() {
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp spacing, found 24dp.",
            sourceLocation = SourceLocation(baseDir.resolve("ui/Card.kt").toString(), 12, 5)
        )

        val colored = ReporterFactory.create(ReporterConfig.Terminal(baseDir = baseDir, ansiEnabled = true))
        val plain = ReporterFactory.create(ReporterConfig.Terminal(baseDir = baseDir, ansiEnabled = false))

        assertIs<TerminalConsoleReporter>(colored)
        assertIs<TerminalConsoleReporter>(plain)
        assertTrue(colored.format(listOf(diagnostic)).contains(TerminalConsoleReporter.ANSI_RED))
        assertFalse(plain.format(listOf(diagnostic)).contains("\u001B["))
        assertTrue(plain.format(listOf(diagnostic)).startsWith("ui/Card.kt:12:5: "))
    }

    /**
     * Verifies that ReporterConfig.Json instantiates JsonAgentReporter and honors prettyPrint and baseDir.
     */
    @Test
    fun `creates JsonAgentReporter honoring prettyPrint and baseDir`() {
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp spacing, found 24dp.",
            expected = "16dp",
            actual = "24dp",
            sourceLocation = SourceLocation(baseDir.resolve("ui/Card.kt").toString(), 12, 5)
        )

        val compact = ReporterFactory.create(ReporterConfig.Json(baseDir = baseDir, prettyPrint = false))
        val pretty = ReporterFactory.create(ReporterConfig.Json(baseDir = baseDir, prettyPrint = true))

        assertIs<JsonAgentReporter>(compact)
        assertIs<JsonAgentReporter>(pretty)
        val compactOutput = compact.format(listOf(diagnostic))
        val prettyOutput = pretty.format(listOf(diagnostic))
        assertFalse(compactOutput.contains('\n'))
        val firstDiagnostic = Json.parseToJsonElement(compactOutput).jsonObject["diagnostics"]?.jsonArray?.first()?.jsonObject
        assertEquals("ui/Card.kt", firstDiagnostic?.get("file")?.jsonPrimitive?.content)
        assertTrue(prettyOutput.contains('\n'))
    }
}
