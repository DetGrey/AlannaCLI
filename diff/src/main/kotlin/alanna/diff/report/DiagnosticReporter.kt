package alanna.diff.report

import alanna.diff.engine.DiffReport
import alanna.diff.engine.LayoutDiagnostic

/**
 * Polymorphic diagnostic reporting strategy (ADR-02, FR-10, FR-11).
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
    fun report(diagnostics: List<LayoutDiagnostic>, sink: Appendable) = report(DiffReport(diagnostics), sink)

    /**
     * Renders the findings of [report] and the number of values it did not compare into [sink],
     * without appending a trailing newline (NFR-06).
     *
     * @param report Findings and values not compared from one diff run.
     * @param sink Target character sink receiving the rendered report.
     */
    fun report(report: DiffReport, sink: Appendable)

    /**
     * Convenience helper that renders [diagnostics] into a complete [String] via [report].
     *
     * @param diagnostics Ordered diagnostics emitted by the conformance diff engine and pre-diff mappers.
     * @return Rendered report string without a trailing newline.
     */
    fun format(diagnostics: List<LayoutDiagnostic>): String = buildString {
        report(diagnostics, this)
    }

    /**
     * Convenience helper that renders [report] into a complete [String].
     *
     * @param report Findings and values not compared from one diff run.
     * @return Rendered report string without a trailing newline.
     */
    fun format(report: DiffReport): String = buildString {
        report(report, this)
    }
}
