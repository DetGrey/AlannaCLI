package alanna.diff.report

import alanna.core.ir.SourceLocation
import alanna.core.ir.dump.SourceLocationFormatter
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import java.nio.file.Path

/**
 * Formats [LayoutDiagnostic] findings as UNIX compiler-style terminal lines with optional ANSI colors
 * and clickable `file:line:column` hyperlinks for Android Studio's integrated terminal (FR-10, NFR-03, NFR-04).
 *
 * The `file:line:column: ` prefix is delegated to [SourceLocationFormatter] and kept free of ANSI escape
 * sequences so IDE console filters reliably detect and hyperlink every source location.
 *
 * @property baseDir Base directory used to relativize displayed source paths.
 * @property ansiEnabled Whether ANSI color codes (red/yellow/green) are applied to severity tags and summary lines.
 */
class TerminalConsoleReporter(
    private val baseDir: Path = Path.of("").toAbsolutePath(),
    private val ansiEnabled: Boolean = true
) {

    /**
     * Writes formatted diagnostic lines in their incoming order and a summary footer
     * (or a green conforming status line when empty) into [sink] (FR-10, NFR-06).
     *
     * @param diagnostics Diagnostics emitted by the conformance diff engine and pre-diff mappers.
     * @param sink Target character sink receiving the rendered terminal output.
     */
    fun report(diagnostics: List<LayoutDiagnostic>, sink: Appendable) {
        if (diagnostics.isEmpty()) {
            sink.append(colorize(CONFORMING_MESSAGE, ANSI_GREEN))
            return
        }

        var errorCount = 0
        var warningCount = 0

        diagnostics.forEachIndexed { index, diagnostic ->
            if (index > 0) {
                sink.append('\n')
            }
            when (diagnostic.severity) {
                DiagnosticSeverity.ERROR -> errorCount++
                DiagnosticSeverity.WARNING -> warningCount++
            }
            sink.append(formatDiagnosticLine(diagnostic))
        }

        sink.append("\n\n")
        sink.append(formatSummaryLine(errorCount, warningCount))
    }

    /**
     * Formats [diagnostics] into a complete terminal report string using [report].
     *
     * @param diagnostics Diagnostics emitted by the conformance diff engine and pre-diff mappers.
     * @return Rendered terminal report string without a trailing newline.
     */
    fun format(diagnostics: List<LayoutDiagnostic>): String {
        val builder = StringBuilder()
        report(diagnostics, builder)
        return builder.toString()
    }

    /**
     * Formats a single [LayoutDiagnostic] as `<locationPrefix>[SEVERITY: RULE_ID] <message><figmaSuffix>`.
     */
    private fun formatDiagnosticLine(diagnostic: LayoutDiagnostic): String {
        val locationPrefix = formatLocationPrefix(diagnostic.sourceLocation)
        val severityTag = formatSeverityTag(diagnostic.severity, diagnostic.ruleId)
        val figmaReference = formatFigmaReference(diagnostic.figmaNodeName, diagnostic.figmaNodeId)
        return "$locationPrefix$severityTag ${diagnostic.message}$figmaReference"
    }

    /**
     * Formats [location] as an uncolored UNIX compiler prefix via [SourceLocationFormatter],
     * or returns an empty string when no source location is available.
     */
    private fun formatLocationPrefix(location: SourceLocation?): String {
        if (location == null) {
            return ""
        }
        return SourceLocationFormatter.formatCompilerPrefix(location, baseDir)
    }

    /**
     * Formats `[SEVERITY: RULE_ID]` with red color for errors and yellow color for warnings.
     */
    private fun formatSeverityTag(severity: DiagnosticSeverity, ruleId: String): String {
        val tag = "[${severity.name}: $ruleId]"
        val ansiColor = when (severity) {
            DiagnosticSeverity.ERROR -> ANSI_RED
            DiagnosticSeverity.WARNING -> ANSI_YELLOW
        }
        return colorize(tag, ansiColor)
    }

    /**
     * Formats optional Figma layer name and node ID traceability metadata as a trailing suffix.
     */
    private fun formatFigmaReference(nodeName: String?, nodeId: String?): String {
        val cleanName = nodeName?.trim().orEmpty()
        val cleanId = nodeId?.trim().orEmpty()

        return when {
            cleanName.isNotEmpty() && cleanId.isNotEmpty() -> " (Figma: $cleanName [$cleanId])"
            cleanName.isNotEmpty() -> " (Figma: $cleanName)"
            cleanId.isNotEmpty() -> " (Figma: $cleanId)"
            else -> ""
        }
    }

    /**
     * Formats the bottom summary footer in red when any error is present, or yellow for warnings only.
     */
    private fun formatSummaryLine(errorCount: Int, warningCount: Int): String {
        val summaryText = "Summary: ${formatCount(errorCount, "error")}, ${formatCount(warningCount, "warning")}."
        val ansiColor = if (errorCount > 0) ANSI_RED else ANSI_YELLOW
        return colorize(summaryText, ansiColor)
    }

    private fun formatCount(count: Int, singularNoun: String): String {
        val noun = if (count == 1) singularNoun else "${singularNoun}s"
        return "$count $noun"
    }

    private fun colorize(text: String, ansiColor: String): String {
        if (!ansiEnabled) {
            return text
        }
        return "$ansiColor$text$ANSI_RESET"
    }

    companion object {
        /** ANSI escape sequence resetting terminal foreground styling. */
        const val ANSI_RESET: String = "\u001B[0m"

        /** ANSI escape sequence for red error highlighting. */
        const val ANSI_RED: String = "\u001B[31m"

        /** ANSI escape sequence for yellow warning highlighting. */
        const val ANSI_YELLOW: String = "\u001B[33m"

        /** ANSI escape sequence for green conforming status output. */
        const val ANSI_GREEN: String = "\u001B[32m"

        /** Status line emitted when no conformance errors or warnings are reported. */
        const val CONFORMING_MESSAGE: String = "[OK] Layout conforms to Figma specification (0 errors, 0 warnings)."
    }
}
