package alanna.diff.engine

import alanna.core.ir.transform.PreDiffWarning

/**
 * Translates pre-diff IR normalization warnings ([PreDiffWarning]) into canonical
 * [LayoutDiagnostic] findings without polluting node-pair validation rules (SRP & ISP).
 */
object PreDiffDiagnosticMapper {

    /** Diagnostic warning ID emitted when a redundant wrapper container was flattened pre-diff. */
    const val REDUNDANT_BOX_WARNING: String = "REDUNDANT_BOX_WARNING"

    /** Diagnostic warning ID emitted when an unresolved dimension token fell back to a heuristic dp value. */
    const val SUGGESTED_DIMENSION_TOKEN_WARNING: String = "SUGGESTED_DIMENSION_TOKEN_WARNING"

    /**
     * Converts all [warnings] collected during IR normalization into [LayoutDiagnostic]s in order.
     *
     * @param warnings Ordered list of pre-diff warnings from normalization and token collection.
     * @return Mapped list of non-blocking [DiagnosticSeverity.WARNING] diagnostics.
     */
    fun mapAll(warnings: List<PreDiffWarning>): List<LayoutDiagnostic> = warnings.map(::map)

    /**
     * Converts a single [PreDiffWarning] into its corresponding [LayoutDiagnostic].
     *
     * @param warning Pre-diff warning produced by IR normalization or unresolved token inspection.
     * @return Canonical [DiagnosticSeverity.WARNING] diagnostic preserving [PreDiffWarning.sourceLocation].
     */
    fun map(warning: PreDiffWarning): LayoutDiagnostic = when (warning) {
        is PreDiffWarning.RedundantBoxWrapper -> LayoutDiagnostic(
            ruleId = REDUNDANT_BOX_WARNING,
            severity = DiagnosticSeverity.WARNING,
            message = "Redundant single-child wrapper container was flattened during IR normalization; consider removing the unnecessary wrapper.",
            sourceLocation = warning.sourceLocation
        )

        is PreDiffWarning.SuggestedDimensionToken -> {
            val formattedDp = formatDp(warning.suggestedDp)
            LayoutDiagnostic(
                ruleId = SUGGESTED_DIMENSION_TOKEN_WARNING,
                severity = DiagnosticSeverity.WARNING,
                message = "Dimension token '${warning.tokenName}' could not be read from the theme, so it was not compared. " +
                    "Its name usually means $formattedDp.",
                actual = warning.tokenName,
                sourceLocation = warning.sourceLocation
            )
        }
    }
}
