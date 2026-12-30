package alanna.diff.report

import alanna.core.ir.dump.SourceLocationFormatter
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.NotComparedValue
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path

/**
 * Formats [LayoutDiagnostic] findings as compact, deterministic, token-efficient JSON intended for
 * autonomous coding agents and MCP tool loops (FR-11, NFR-03, NFR-06).
 *
 * Uses fixed field types with `encodeDefaults = false` to omit absent optional fields cleanly while
 * always preserving top-level summary fields (`status`, `errors`, `warnings`, `notCompared`, `diagnostics`).
 * `notCompared` counts the values of matched pairs that were not compared. With [listNotCompared], the
 * `notComparedValues` list says which values and why. The optional `material3` object names the
 * Material 3 version whose Compose defaults were used.
 * Natural-language `message` text is omitted whenever structured `expected` or `actual` values
 * already capture the discrepancy, and included only when both are `null` (for example
 * `REDUNDANT_BOX_WARNING`). Source paths are normalized relative to [baseDir] with forward slashes
 * via [SourceLocationFormatter].
 *
 * @property baseDir Base directory used to relativize displayed source paths.
 * @property prettyPrint Whether multi-line indented JSON formatting is enabled instead of compact single-line output.
 * @property listNotCompared Whether the `notComparedValues` list is included (`--verbose`).
 */
class JsonAgentReporter(
    private val baseDir: Path = Path.of("").toAbsolutePath(),
    private val prettyPrint: Boolean = false,
    private val listNotCompared: Boolean = false
) : DiagnosticReporter {

    /**
     * Serializes `diagnostics` in their incoming order into [sink] as a JSON report object (FR-11, NFR-06).
     *
     * @param report Findings and values not compared from one diff run.
     * @param sink Target character sink receiving the JSON payload without a trailing newline.
     */
    override fun report(report: DiffReport, sink: Appendable) {
        val diagnostics = report.diagnostics
        var errorCount = 0
        var warningCount = 0
        val entries = diagnostics.map { diagnostic ->
            when (diagnostic.severity) {
                DiagnosticSeverity.ERROR -> errorCount++
                DiagnosticSeverity.WARNING -> warningCount++
            }
            toEntry(diagnostic)
        }

        val status = resolveStatus(errorCount, warningCount)
        val payload = JsonAgentReport(
            status = status,
            provider = report.provider,
            errors = errorCount,
            warnings = warningCount,
            notCompared = report.notCompared.size,
            diagnostics = entries,
            notComparedValues = if (listNotCompared) report.notCompared.map(::toNotComparedEntry) else null,
            material3 = report.material3?.let { JsonMaterial3Entry(found = it.found, used = it.used, source = it.source) }
        )
        val serializer = if (prettyPrint) PRETTY_JSON else COMPACT_JSON
        sink.append(serializer.encodeToString(payload))
    }

    /**
     * Maps a single [LayoutDiagnostic] into its compact, fixed-typed JSON entry DTO.
     */
    private fun toEntry(diagnostic: LayoutDiagnostic): JsonDiagnosticEntry {
        val location = diagnostic.sourceLocation
        val includeMessage = diagnostic.expected == null && diagnostic.actual == null
        return JsonDiagnosticEntry(
            rule = diagnostic.ruleId,
            severity = diagnostic.severity.name,
            file = location?.let { SourceLocationFormatter.formatDisplayPath(it.file, baseDir) },
            line = location?.line,
            col = location?.column,
            expected = diagnostic.expected,
            actual = diagnostic.actual,
            message = if (includeMessage) diagnostic.message else null,
            designId = diagnostic.figmaNodeId?.trim()?.takeIf { it.isNotEmpty() },
            designName = diagnostic.figmaNodeName?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * Maps a value that was not compared into its JSON entry DTO.
     */
    private fun toNotComparedEntry(value: NotComparedValue): JsonNotComparedEntry {
        val location = value.sourceLocation
        return JsonNotComparedEntry(
            property = value.property,
            reason = value.reason,
            file = location?.let { SourceLocationFormatter.formatDisplayPath(it.file, baseDir) },
            line = location?.line,
            col = location?.column,
            designId = value.figmaNodeId?.trim()?.takeIf { it.isNotEmpty() },
            designName = value.figmaNodeName?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    private fun resolveStatus(errorCount: Int, warningCount: Int): String = when {
        errorCount > 0 -> STATUS_FAIL
        warningCount > 0 -> STATUS_WARNING
        else -> STATUS_OK
    }

    /**
     * Top-level JSON report shape read by AI agents.
     */
    @Serializable
    private data class JsonAgentReport(
        val status: String,
        val provider: String? = null,
        val errors: Int,
        val warnings: Int,
        val notCompared: Int,
        val diagnostics: List<JsonDiagnosticEntry>,
        val notComparedValues: List<JsonNotComparedEntry>? = null,
        val material3: JsonMaterial3Entry? = null
    )

    /**
     * JSON shape of the Material 3 version of the run, e.g.
     * `{"found":"1.3.2","used":"1.3","source":"gradle"}`. `found` is left out when no version was found.
     */
    @Serializable
    private data class JsonMaterial3Entry(
        val found: String? = null,
        val used: String,
        val source: String
    )

    /**
     * JSON shape of one value that was not compared, listed with `--verbose`.
     */
    @Serializable
    private data class JsonNotComparedEntry(
        val property: String,
        val reason: String,
        val file: String? = null,
        val line: Int? = null,
        val col: Int? = null,
        val designId: String? = null,
        val designName: String? = null
    )

    /**
     * JSON shape of one diagnostic in the agent report.
     */
    @Serializable
    private data class JsonDiagnosticEntry(
        val rule: String,
        val severity: String,
        val file: String? = null,
        val line: Int? = null,
        val col: Int? = null,
        val expected: String? = null,
        val actual: String? = null,
        val message: String? = null,
        val designId: String? = null,
        val designName: String? = null
    )

    companion object {
        /** Top-level report status when neither errors nor warnings are present. */
        const val STATUS_OK: String = "ok"

        /** Top-level report status when only non-blocking warnings are present. */
        const val STATUS_WARNING: String = "warning"

        /** Top-level report status when one or more blocking errors are present. */
        const val STATUS_FAIL: String = "fail"

        @OptIn(ExperimentalSerializationApi::class)
        private val COMPACT_JSON = Json {
            prettyPrint = false
            encodeDefaults = false
            explicitNulls = false
        }

        @OptIn(ExperimentalSerializationApi::class)
        private val PRETTY_JSON = Json {
            prettyPrint = true
            encodeDefaults = false
            explicitNulls = false
        }
    }
}
