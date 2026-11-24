package alanna.diff.engine

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation

/**
 * Severity level for a layout conformance diagnostic reported by the diffing engine
 * (FR-10, FR-11, NFR-03).
 */
enum class DiagnosticSeverity {
    /** Blocking layout conformance violation (causes CLI exit code 1). */
    ERROR,

    /** Non-blocking advisory finding such as an AI code smell or extra node (CLI exit code 0 unless `--fail-on-warning`). */
    WARNING
}

/**
 * Immutable diagnostic finding emitted when Compose IR deviates from Figma IR
 * or exhibits a static layout smell (FR-07..FR-13, NFR-03).
 *
 * @property ruleId Stable machine-readable identifier of the diagnostic rule or violation kind.
 * @property severity Whether this finding is a blocking [DiagnosticSeverity.ERROR] or [DiagnosticSeverity.WARNING].
 * @property message Actionable human-readable description explaining the discrepancy.
 * @property expected Expected value derived from the Figma specification, if applicable.
 * @property actual Observed value derived from Compose source code, if applicable.
 * @property sourceLocation Exact 1-based Compose source location for clickable IDE hyperlinks (FR-10, NFR-03).
 * @property figmaNodeId Unique Figma node identifier (e.g. `"1:46"`) for design traceability.
 * @property figmaNodeName Human-readable Figma layer name for design traceability.
 */
data class LayoutDiagnostic(
    val ruleId: String,
    val severity: DiagnosticSeverity,
    val message: String,
    val expected: String? = null,
    val actual: String? = null,
    val sourceLocation: SourceLocation? = null,
    val figmaNodeId: String? = null,
    val figmaNodeName: String? = null
) {
    init {
        require(ruleId.isNotBlank()) { "LayoutDiagnostic ruleId must not be blank." }
        require(message.isNotBlank()) { "LayoutDiagnostic message must not be blank." }
    }

    /**
     * Returns an immutable copy enriched with Figma design traceability metadata ([figmaNodeId],
     * [figmaNodeName]) from [figma] and defaulting [sourceLocation] to [compose]'s source location
     * when not already set (NFR-03).
     *
     * Preserves an existing non-null [sourceLocation] so rules can attach finer-grained modifier
     * locations (such as specific padding or spacing lines) before enriching node metadata.
     *
     * @param figma Matched Figma IR node providing `id` and `name`.
     * @param compose Matched Compose IR node providing the fallback source location.
     * @return A copy of this diagnostic linked to both Figma and Compose references.
     */
    fun withNodes(
        figma: LayoutNode,
        compose: LayoutNode
    ): LayoutDiagnostic = copy(
        sourceLocation = sourceLocation ?: compose.sourceLocation,
        figmaNodeId = figma.id,
        figmaNodeName = figma.name
    )
}
