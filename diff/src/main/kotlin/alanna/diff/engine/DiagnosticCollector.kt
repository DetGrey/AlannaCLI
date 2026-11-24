package alanna.diff.engine

import alanna.core.ir.SourceLocation

/**
 * Deterministic accumulator for [LayoutDiagnostic] findings emitted during a single diff run
 * (A.19 §4.4.6, NFR-06).
 *
 * Preserves insertion order and supports scoped deduplication so repeated template nodes
 * inside a [alanna.core.ir.RepeatNode] do not spam duplicate errors for the same source line.
 */
class DiagnosticCollector {

    private val collected: MutableList<LayoutDiagnostic> = mutableListOf()

    /** True when no diagnostics have been recorded. */
    val isEmpty: Boolean
        get() = collected.isEmpty()

    /** Total number of recorded diagnostics. */
    val size: Int
        get() = collected.size

    /** True when at least one [DiagnosticSeverity.ERROR] diagnostic has been recorded. */
    val hasErrors: Boolean
        get() = collected.any { it.severity == DiagnosticSeverity.ERROR }

    /** True when at least one [DiagnosticSeverity.WARNING] diagnostic has been recorded. */
    val hasWarnings: Boolean
        get() = collected.any { it.severity == DiagnosticSeverity.WARNING }

    /**
     * Appends a single [diagnostic] in deterministic encounter order.
     *
     * @param diagnostic Finding to record.
     */
    fun add(diagnostic: LayoutDiagnostic) {
        collected.add(diagnostic)
    }

    /**
     * Appends all [diagnostics] in their existing iteration order.
     *
     * @param diagnostics Ordered collection of findings to record.
     */
    fun addAll(diagnostics: Collection<LayoutDiagnostic>) {
        if (diagnostics.isNotEmpty()) {
            collected.addAll(diagnostics)
        }
    }

    /**
     * Appends [diagnostics] while skipping entries whose deduplication key has already been seen
     * in [seenKeys], preventing duplicate reports across repeated [alanna.core.ir.RepeatNode] iterations.
     *
     * @param diagnostics Findings emitted during a repeat iteration.
     * @param seenKeys Mutable set tracking unique keys already emitted within the active repeat scope.
     */
    fun addAllDeduplicated(
        diagnostics: Collection<LayoutDiagnostic>,
        seenKeys: MutableSet<DiagnosticKey>
    ) {
        for (diagnostic in diagnostics) {
            val key = DiagnosticKey.from(diagnostic)
            if (seenKeys.add(key)) {
                collected.add(diagnostic)
            }
        }
    }

    /**
     * Returns an immutable snapshot of all collected diagnostics in insertion order.
     */
    fun diagnostics(): List<LayoutDiagnostic> = collected.toList()

    /**
     * Scoped deduplication key identifying semantically identical diagnostics for the same
     * Compose source location across repeated template evaluations.
     */
    data class DiagnosticKey(
        val ruleId: String,
        val severity: DiagnosticSeverity,
        val sourceLocation: SourceLocation?,
        val expected: String?,
        val actual: String?
    ) {
        companion object {
            /**
             * Builds a deduplication key from [diagnostic].
             */
            fun from(diagnostic: LayoutDiagnostic): DiagnosticKey = DiagnosticKey(
                ruleId = diagnostic.ruleId,
                severity = diagnostic.severity,
                sourceLocation = diagnostic.sourceLocation,
                expected = diagnostic.expected,
                actual = diagnostic.actual
            )
        }
    }
}
