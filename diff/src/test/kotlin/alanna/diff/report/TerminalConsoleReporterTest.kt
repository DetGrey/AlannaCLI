package alanna.diff.report

import alanna.core.ir.SourceLocation
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.Material3Info
import alanna.diff.shared.NotComparedValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [TerminalConsoleReporter], verifying clickable UNIX compiler-style hyperlinks,
 * ANSI red/yellow/green formatting, Figma traceability metadata, summary pluralization, and
 * incoming order preservation (FR-10, NFR-03, NFR-04, NFR-06).
 */
class TerminalConsoleReporterTest {

    private val baseDir: Path = Path.of("MyApp").toAbsolutePath()

    /**
     * Verifies that an empty diagnostic list renders the green ANSI-colored conforming status message
     * when ANSI output is enabled.
     */
    @Test
    fun `formats empty diagnostics as green conforming status line when ANSI is enabled`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = true)

        val output = reporter.format(emptyList())

        assertEquals(
            "${TerminalConsoleReporter.ANSI_GREEN}${TerminalConsoleReporter.CONFORMING_MESSAGE}${TerminalConsoleReporter.ANSI_RESET}",
            output
        )
    }

    /**
     * Verifies that an empty diagnostic list renders plain conforming text without ANSI escape
     * codes when ANSI output is disabled.
     */
    @Test
    fun `formats empty diagnostics without ANSI codes when ANSI is disabled`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)

        val output = reporter.format(emptyList())

        assertEquals(TerminalConsoleReporter.CONFORMING_MESSAGE, output)
        assertFalse(output.contains('\u001B'))
    }

    /**
     * Verifies that paths inside baseDir are relativized with forward slashes and keep the
     * clickable `file:line:column: ` prefix free of ANSI codes even when ANSI is enabled.
     */
    @Test
    fun `formats clickable relative UNIX prefix without ANSI codes for paths inside baseDir`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = true)
        val diagnostic = LayoutDiagnostic(
            ruleId = "SPACING_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp spacing, found 24dp.",
            sourceLocation = SourceLocation(baseDir.resolve(Path.of("app", "src", "Screen.kt")).toString(), 42, 13)
        )

        val output = reporter.format(listOf(diagnostic))

        val expectedPrefix = "app/src/Screen.kt:42:13: "
        assertTrue(
            output.startsWith(
                "$expectedPrefix${TerminalConsoleReporter.ANSI_RED}[ERROR: SPACING_MISMATCH]${TerminalConsoleReporter.ANSI_RESET}"
            )
        )
    }

    /**
     * Verifies that paths outside baseDir preserve their full path normalized with forward slashes
     * so Android Studio can still resolve the clickable hyperlink.
     */
    @Test
    fun `preserves forward-normalized path when source file is outside baseDir`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val sourceFile = baseDir.resolveSibling("SharedUi").resolve("Typography.kt")
        val diagnostic = LayoutDiagnostic(
            ruleId = "FONT_SIZE_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16sp font size, found 14sp.",
            sourceLocation = SourceLocation(sourceFile.toString(), 9, 5)
        )

        val firstLine = reporter.format(listOf(diagnostic)).lineSequence().first()

        assertEquals(
            "${sourceFile.toString().replace('\\', '/')}:9:5: [ERROR: FONT_SIZE_MISMATCH] Expected 16sp font size, found 14sp.",
            firstLine
        )
    }

    /**
     * Verifies that ERROR tags are colored red and WARNING tags are colored yellow when ANSI is enabled,
     * while plain mode omits all ANSI escape sequences.
     */
    @ParameterizedTest(name = "severity {0} uses expected ANSI sequence and plain fallback")
    @MethodSource("severityColorCases")
    fun `applies expected ANSI color per severity and strips escapes when disabled`(
        severity: DiagnosticSeverity,
        expectedAnsiPrefix: String
    ) {
        val diagnostic = LayoutDiagnostic(
            ruleId = "TEST_RULE",
            severity = severity,
            message = "Actionable message.",
            sourceLocation = SourceLocation("app/src/Screen.kt", 10, 4)
        )

        val coloredFirstLine = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = true)
            .format(listOf(diagnostic))
            .lineSequence()
            .first()
        val plainFirstLine = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
            .format(listOf(diagnostic))
            .lineSequence()
            .first()

        assertEquals(
            "app/src/Screen.kt:10:4: $expectedAnsiPrefix[${severity.name}: TEST_RULE]${TerminalConsoleReporter.ANSI_RESET} Actionable message.",
            coloredFirstLine
        )
        assertEquals(
            "app/src/Screen.kt:10:4: [${severity.name}: TEST_RULE] Actionable message.",
            plainFirstLine
        )
        assertFalse(plainFirstLine.contains('\u001B'))
    }

    /**
     * Verifies all Figma traceability suffix combinations (name + id, name only, id only, absent, and blank).
     */
    @ParameterizedTest(name = "figmaName={0}, figmaId={1} formats suffix \"{2}\"")
    @MethodSource("figmaReferenceCases")
    fun `formats optional Figma node traceability suffix cleanly`(
        figmaNodeName: String?,
        figmaNodeId: String?,
        expectedSuffix: String
    ) {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val diagnostic = LayoutDiagnostic(
            ruleId = "PADDING_TOP_MISMATCH",
            severity = DiagnosticSeverity.ERROR,
            message = "Expected 16dp top padding, found 8dp.",
            sourceLocation = SourceLocation("app/src/Screen.kt", 12, 5),
            figmaNodeName = figmaNodeName,
            figmaNodeId = figmaNodeId
        )

        val firstLine = reporter.format(listOf(diagnostic)).lineSequence().first()

        assertEquals(
            "app/src/Screen.kt:12:5: [ERROR: PADDING_TOP_MISMATCH] Expected 16dp top padding, found 8dp.$expectedSuffix",
            firstLine
        )
    }

    /**
     * Verifies that diagnostics without a source location omit the `file:line:column: ` prefix cleanly
     * without generating invalid `:0:0:` coordinates.
     */
    @Test
    fun `omits location prefix when diagnostic has no sourceLocation`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val diagnostic = LayoutDiagnostic(
            ruleId = "SUGGESTED_DIMENSION_TOKEN_WARNING",
            severity = DiagnosticSeverity.WARNING,
            message = "Unresolved token 'Spacing.medium' uses suggested approximation 16dp.",
            sourceLocation = null
        )

        val firstLine = reporter.format(listOf(diagnostic)).lineSequence().first()

        assertEquals(
            "[WARNING: SUGGESTED_DIMENSION_TOKEN_WARNING] Unresolved token 'Spacing.medium' uses suggested approximation 16dp.",
            firstLine
        )
    }

    /**
     * Verifies summary footer singular/plural grammar and red vs. yellow ANSI coloring across
     * warning-only and error-containing diagnostic sets.
     */
    @ParameterizedTest(name = "{0} errors and {1} warnings renders \"{2}\"")
    @MethodSource("summaryCases")
    fun `formats summary line with accurate singular plural grammar and severity color`(
        errorCount: Int,
        warningCount: Int,
        expectedSummaryText: String,
        expectedAnsiColor: String
    ) {
        val diagnostics = buildList {
            repeat(errorCount) { index ->
                add(
                    LayoutDiagnostic(
                        ruleId = "ERR_$index",
                        severity = DiagnosticSeverity.ERROR,
                        message = "Error $index.",
                        sourceLocation = SourceLocation("app/src/Screen.kt", index + 1, 1)
                    )
                )
            }
            repeat(warningCount) { index ->
                add(
                    LayoutDiagnostic(
                        ruleId = "WARN_$index",
                        severity = DiagnosticSeverity.WARNING,
                        message = "Warning $index.",
                        sourceLocation = SourceLocation("app/src/Screen.kt", errorCount + index + 1, 1)
                    )
                )
            }
        }
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = true)

        val lastLine = reporter.format(diagnostics).lineSequence().last()

        assertEquals("$expectedAnsiColor$expectedSummaryText${TerminalConsoleReporter.ANSI_RESET}", lastLine)
    }

    /**
     * Verifies that report preserves the exact incoming diagnostic order without reordering
     * across multiple files or unlocated entries.
     */
    @Test
    fun `preserves incoming diagnostic order across files and unlocated entries`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val diagnostics = listOf(
            LayoutDiagnostic(
                ruleId = "PADDING_TOP_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Screen header padding.",
                sourceLocation = SourceLocation("app/src/Screen.kt", 18, 5)
            ),
            LayoutDiagnostic(
                ruleId = "SPACING_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Inlined card spacing.",
                sourceLocation = SourceLocation("app/src/components/HeaderCard.kt", 14, 9)
            ),
            LayoutDiagnostic(
                ruleId = "GENERAL_WARNING",
                severity = DiagnosticSeverity.WARNING,
                message = "Unlocated warning stays in place.",
                sourceLocation = null
            ),
            LayoutDiagnostic(
                ruleId = "HARDCODED_OFFSET_WARNING",
                severity = DiagnosticSeverity.WARNING,
                message = "Screen footer offset.",
                sourceLocation = SourceLocation("app/src/Screen.kt", 42, 5)
            )
        )

        val rendered = reporter.format(diagnostics)

        assertEquals(
            """
            app/src/Screen.kt:18:5: [ERROR: PADDING_TOP_MISMATCH] Screen header padding.
            app/src/components/HeaderCard.kt:14:9: [ERROR: SPACING_MISMATCH] Inlined card spacing.
            [WARNING: GENERAL_WARNING] Unlocated warning stays in place.
            app/src/Screen.kt:42:5: [WARNING: HARDCODED_OFFSET_WARNING] Screen footer offset.

            Summary: 2 errors, 2 warnings.
            """.trimIndent(),
            rendered
        )
    }

    /**
     * Verifies that report appends identical formatted output to an external Appendable sink
     * and yields deterministic results across repeated invocations (NFR-06).
     */
    @Test
    fun `report writes identical deterministic output to Appendable sink as format`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = true)
        val diagnostics = listOf(
            LayoutDiagnostic(
                ruleId = "SPACING_MISMATCH",
                severity = DiagnosticSeverity.ERROR,
                message = "Expected 16dp spacing, found 24dp.",
                sourceLocation = SourceLocation("app/src/Screen.kt", 21, 9),
                figmaNodeName = "HeaderColumn",
                figmaNodeId = "1:46"
            )
        )
        val sink = StringBuilder()

        reporter.report(diagnostics, sink)
        val firstFormat = reporter.format(diagnostics)
        val secondFormat = reporter.format(diagnostics)

        assertEquals(firstFormat, sink.toString())
        assertEquals(firstFormat, secondFormat)
    }

    companion object {
        /**
         * Supplies the cases for `applies expected ANSI color per severity and strips escapes when disabled`.
         */
        @JvmStatic
        fun severityColorCases(): List<Arguments> = listOf(
            Arguments.of(DiagnosticSeverity.ERROR, TerminalConsoleReporter.ANSI_RED),
            Arguments.of(DiagnosticSeverity.WARNING, TerminalConsoleReporter.ANSI_YELLOW)
        )

        /**
         * Supplies the cases for `formats optional Figma node traceability suffix cleanly`.
         */
        @JvmStatic
        fun figmaReferenceCases(): List<Arguments> = listOf(
            Arguments.of("HeaderColumn", "1:46", " (Design: HeaderColumn [1:46])"),
            Arguments.of("HeaderColumn", null, " (Design: HeaderColumn)"),
            Arguments.of(null, "1:46", " (Design: 1:46)"),
            Arguments.of(null, null, ""),
            Arguments.of("   ", "\t", "")
        )

        /**
         * Supplies the cases for `formats summary line with accurate singular plural grammar and severity color`.
         */
        @JvmStatic
        fun summaryCases(): List<Arguments> = listOf(
            Arguments.of(0, 1, "Summary: 0 errors, 1 warning.", TerminalConsoleReporter.ANSI_YELLOW),
            Arguments.of(0, 2, "Summary: 0 errors, 2 warnings.", TerminalConsoleReporter.ANSI_YELLOW),
            Arguments.of(1, 0, "Summary: 1 error, 0 warnings.", TerminalConsoleReporter.ANSI_RED),
            Arguments.of(2, 1, "Summary: 2 errors, 1 warning.", TerminalConsoleReporter.ANSI_RED)
        )
    }

    /**
     * Verifies that a conforming report with values not compared states their number and how to list them.
     */
    @Test
    fun `adds the not-compared count and the verbose hint to the conforming message`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)

        val output = reporter.format(DiffReport(emptyList(), listOf(notComparedValue)))

        assertEquals(
            "[OK] Layout conforms to design specification (0 errors, 0 warnings, 1 value not compared, use --verbose to list them).",
            output
        )
    }

    /**
     * Verifies that each value not compared gets its own clickable line when listing is on.
     */
    @Test
    fun `lists each value not compared before the summary when listing is on`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false, listNotCompared = true)

        val output = reporter.format(DiffReport(emptyList(), listOf(notComparedValue)))

        assertEquals(
            "app/Screen.kt:42:9: [NOT COMPARED] text color: Theme color 'primary' could not be resolved (Design: Title [1:23])\n\n" +
                "[OK] Layout conforms to design specification (0 errors, 0 warnings, 1 value not compared).",
            output
        )
    }

    /**
     * Verifies that the summary after findings ends with the not-compared count.
     */
    @Test
    fun `adds the not-compared count to the summary after findings`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val diagnostic = LayoutDiagnostic("SPACING_MISMATCH", DiagnosticSeverity.ERROR, "Expected 8dp spacing, found 12dp.")

        val output = reporter.format(DiffReport(listOf(diagnostic), listOf(notComparedValue, notComparedValue.copy(property = "font size"))))

        assertTrue(output.endsWith("Summary: 1 error, 0 warnings, 2 values not compared, use --verbose to list them."), output)
    }

    private val notComparedValue = NotComparedValue(
        property = "text color",
        reason = "Theme color 'primary' could not be resolved",
        sourceLocation = SourceLocation(baseDir.resolve("app/Screen.kt").toString(), 42, 9),
        figmaNodeId = "1:23",
        figmaNodeName = "Title"
    )

    /**
     * Verifies the note before the result when the defaults are not those of the project's version.
     */
    @ParameterizedTest(name = "notes found version \"{0}\" with used version {1}")
    @CsvSource(
        "1.2.1, 1.3, '[INFO] Material 3 1.2.1 is not supported. Using the defaults of 1.3.'",
        ", 1.4, '[INFO] No Material 3 version found in the Gradle files. Using the defaults of 1.4. Set it with --material3.'"
    )
    fun `notes when the defaults of another Material 3 version are used`(found: String?, used: String, expectedNote: String) {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val material3 = Material3Info(found = found, used = used, source = if (found == null) "default" else "gradle", usesFoundVersion = false)

        val output = reporter.format(DiffReport(emptyList(), material3 = material3))

        assertEquals("$expectedNote\n\n[OK] Layout conforms to design specification (0 errors, 0 warnings).", output)
    }

    /**
     * Verifies that no note is written when the defaults of the project's own version are used.
     */
    @Test
    fun `writes no note when the found Material 3 version is used`() {
        val reporter = TerminalConsoleReporter(baseDir = baseDir, ansiEnabled = false)
        val material3 = Material3Info(found = "1.3.2", used = "1.3", source = "gradle", usesFoundVersion = true)

        val output = reporter.format(DiffReport(emptyList(), material3 = material3))

        assertEquals(reporter.format(DiffReport(emptyList())), output)
    }
}
