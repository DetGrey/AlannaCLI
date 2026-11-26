package alanna.diff.report

import alanna.diff.engine.LayoutDiagnostic

/**
 * Polymorphic diagnostic reporting strategy (A.19 §4.4.7, ADR-02, FR-10, FR-11).
 *
 * Abstracts formatting targets—such as human-readable terminal links, compact agent JSON, and
 * future OASIS SARIF v2.1.0 exports (FR-17)—behind a uniform sink-based contract so callers
 * and CLI runners stay decoupled from concrete serialization formats.
 */
interface DiagnosticReporter {

    /**
     * Renders [diagnostics] in order and writes the formatted output into [sink] without
     * appending a trailing newline (NFR-06).
     *
     * @param diagnostics Ordered diagnostics emitted by the conformance diff engine and pre-diff mappers.
     * @param sink Target character sink receiving the rendered report.
     */
    fun report(diagnostics: List<LayoutDiagnostic>, sink: Appendable)

    /**
     * Convenience helper that renders [diagnostics] into a complete [String] via [report].
     *
     * @param diagnostics Ordered diagnostics emitted by the conformance diff engine and pre-diff mappers.
     * @return Rendered report string without a trailing newline.
     */
    fun format(diagnostics: List<LayoutDiagnostic>): String = buildString {
        report(diagnostics, this)
    }
}
