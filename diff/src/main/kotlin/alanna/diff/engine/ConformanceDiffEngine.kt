package alanna.diff.engine

import alanna.core.ir.LayoutNode

/**
 * Stateless entry facade for running deterministic layout conformance diffing between
 * a canonical Figma IR tree and a canonical Compose IR tree (ADR-05, A.19, A.21, NFR-06).
 *
 * Allocates a fresh [DiagnosticCollector] per invocation so repeated runs (such as `--watch`
 * on-save cycles) remain completely isolated and thread-safe.
 *
 * @property visitor External visitor (Parr Pattern 13) executing synchronous tree traversal.
 */
class ConformanceDiffEngine(
    private val visitor: IRConformanceDiffVisitor = IRConformanceDiffVisitor()
) {

    /**
     * Convenience constructor creating a [ConformanceDiffEngine] backed by a default
     * [IRConformanceDiffVisitor] configured with [nodePairEvaluator] (such as a `CompositeRuleEngine`).
     *
     * @param nodePairEvaluator Evaluator invoked for each matched `(figma, compose)` node pair.
     */
    constructor(
        nodePairEvaluator: NodePairEvaluator
    ) : this(IRConformanceDiffVisitor(nodePairEvaluator = nodePairEvaluator))

    /**
     * Compares [figmaTree] against [composeTree] under [context] and returns an immutable,
     * deterministic list of [LayoutDiagnostic] findings.
     *
     * Any pre-diff warnings in [ValidationContext.preDiffWarnings] are mapped once per diff run
     * via [PreDiffDiagnosticMapper] and interleaved into matching same-file source positions
     * without disrupting tree-traversal order.
     *
     * @param figmaTree Root node of the normalized canonical Figma IR tree.
     * @param composeTree Root node of the normalized canonical Compose IR tree.
     * @param context Validation parameters including numerical tolerance and pre-diff warnings.
     * @return Ordered list of collected diagnostics (empty when fully conforming).
     */
    fun diff(
        figmaTree: LayoutNode,
        composeTree: LayoutNode,
        context: ValidationContext = ValidationContext()
    ): List<LayoutDiagnostic> {
        val collector = DiagnosticCollector()
        visitor.visit(
            figma = figmaTree,
            compose = composeTree,
            context = context,
            collector = collector
        )
        collector.addAllInterleaved(PreDiffDiagnosticMapper.mapAll(context.preDiffWarnings))
        return collector.diagnostics()
    }
}
