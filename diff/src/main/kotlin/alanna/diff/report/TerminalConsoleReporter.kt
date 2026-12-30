package alanna.diff.report

import alanna.core.ir.SourceLocation
import alanna.core.ir.dump.SourceLocationFormatter
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.Material3Info
import alanna.diff.shared.NotComparedValue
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
 * @property listNotCompared Whether each value that was not compared gets its own line (`--verbose`).
 *   Without it, only their number is shown.
 */
class TerminalConsoleReporter(
    private val baseDir: Path = Path.of("").toAbsolutePath(),
    private val ansiEnabled: Boolean = true,
    private val listNotCompared: Boolean = false
) : DiagnosticReporter {

    /**
     * Writes formatted diagnostic lines in their incoming order and a summary footer
     * (or a green conforming status line when empty) into [sink] (FR-10, NFR-06).
     *
     * When values were not compared, their number is added to the summary or status line, e.g.
     * `4 values not compared`. With [listNotCompared], each one is listed before the summary as
     * `file:line:col: [NOT COMPARED] text color: <reason>`.
     *
     * @param report Findings and values not compared from one diff run.
     * @param sink Target character sink receiving the rendered terminal output.
     */
    override fun report(report: DiffReport, sink: Appendable) {
        val diagnostics = report.diagnostics
        val notCompared = report.notCompared
        report.material3?.let(::formatMaterial3Line)?.let { sink.append(it).append("\n\n") }
        val lines = diagnostics.map(::formatDiagnosticLine) +
            if (listNotCompared) notCompared.map(::formatNotComparedLine) else emptyList()
        if (lines.isNotEmpty()) {
            sink.append(lines.joinToString("\n"))
            sink.append("\n\n")
        }
        if (diagnostics.isEmpty()) {
            val message = if (notCompared.isEmpty()) CONFORMING_MESSAGE
                else "[OK] Layout conforms to design specification (0 errors, 0 warnings, ${formatNotCompared(notCompared.size)})."
            sink.append(colorize(message, ANSI_GREEN))
            return
        }
        val errorCount = diagnostics.count { it.severity == DiagnosticSeverity.ERROR }
        val warningCount = diagnostics.size - errorCount
        sink.append(formatSummaryLine(errorCount, warningCount, notCompared.size))
    }

    /**
     * Formats a note when the Compose defaults are not those of the project's own Material 3 version,
     * e.g. `[INFO] Material 3 1.2.1 is not supported. Using the defaults of 1.3.`
     *
     * @return The note, or `null` when the defaults of the found version were used.
     */
    private fun formatMaterial3Line(material3: Material3Info): String? {
        if (material3.usesFoundVersion) return null
        val tag = colorize("[INFO]", ANSI_CYAN)
        val found = material3.found
            ?: return "$tag No Material 3 version found in the Gradle files. Using the defaults of ${material3.used}. Set it with --material3."
        return "$tag Material 3 $found is not supported. Using the defaults of ${material3.used}."
    }

    /**
     * Formats one value that was not compared, e.g.
     * `Screen.kt:42:9: [NOT COMPARED] text color: Theme color 'primary' could not be resolved (Figma: Title [1:23])`.
     */
    private fun formatNotComparedLine(value: NotComparedValue): String {
        val locationPrefix = formatLocationPrefix(value.sourceLocation)
        val tag = colorize("[NOT COMPARED]", ANSI_CYAN)
        val designReference = formatDesignReference(value.figmaNodeName, value.figmaNodeId)
        return "$locationPrefix$tag ${value.property}: ${value.reason}$designReference"
    }

    /**
     * Formats the number of values not compared, with a hint to list them when they are not listed.
     */
    private fun formatNotCompared(count: Int): String {
        val noun = if (count == 1) "value" else "values"
        val hint = if (listNotCompared) "" else ", use --verbose to list them"
        return "$count $noun not compared$hint"
    }

    /**
     * Formats a single [LayoutDiagnostic] as `<locationPrefix>[SEVERITY: RULE_ID] <message><figmaSuffix>`.
     */
    private fun formatDiagnosticLine(diagnostic: LayoutDiagnostic): String {
        val locationPrefix = formatLocationPrefix(diagnostic.sourceLocation)
        val severityTag = formatSeverityTag(diagnostic.severity, diagnostic.ruleId)
        val designReference = formatDesignReference(diagnostic.figmaNodeName, diagnostic.figmaNodeId)
        return "$locationPrefix$severityTag ${diagnostic.message}$designReference"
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
     * Formats optional design layer name and node ID traceability metadata as a trailing suffix.
     */
    private fun formatDesignReference(nodeName: String?, nodeId: String?): String {
        val cleanName = nodeName?.trim().orEmpty()
        val cleanId = nodeId?.trim().orEmpty()

        return when {
            cleanName.isNotEmpty() && cleanId.isNotEmpty() -> " (Design: $cleanName [$cleanId])"
            cleanName.isNotEmpty() -> " (Design: $cleanName)"
            cleanId.isNotEmpty() -> " (Design: $cleanId)"
            else -> ""
        }
    }

    /**
     * Formats the bottom summary footer in red when any error is present, or yellow for warnings only.
     * The number of values not compared is added when it is above zero.
     */
    private fun formatSummaryLine(errorCount: Int, warningCount: Int, notComparedCount: Int): String {
        val notCompared = if (notComparedCount > 0) ", ${formatNotCompared(notComparedCount)}" else ""
        val summaryText = "Summary: ${formatCount(errorCount, "error")}, ${formatCount(warningCount, "warning")}$notCompared."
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

        /** ANSI escape sequence for cyan `[NOT COMPARED]` tags. */
        const val ANSI_CYAN: String = "\u001B[36m"

        /** Status line emitted when no conformance errors or warnings are reported. */
        const val CONFORMING_MESSAGE: String = "[OK] Layout conforms to design specification (0 errors, 0 warnings)."
    }
}
