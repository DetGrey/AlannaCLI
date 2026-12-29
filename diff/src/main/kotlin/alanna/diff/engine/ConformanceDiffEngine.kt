package alanna.diff.engine

import alanna.core.ir.LayoutNode
import alanna.diff.shared.DiffReport
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.NodePairEvaluator
import alanna.diff.shared.NotComparedCollector
import alanna.diff.shared.ValidationContext

/**
 * Stateless entry facade for running deterministic layout conformance diffing between
 * a canonical Figma IR tree and a canonical Compose IR tree (ADR-05, NFR-06).
 *
 * Allocates a fresh [DiagnosticCollector] per invocation so repeated runs (such as `--watch`
 * on-save cycles) remain completely isolated and thread-safe.
 *
 * @property visitor External visitor (Parr Pattern 13) executing synchronous tree traversal.
 */
class ConformanceDiffEngine(
    private val visitor: IrConformanceDiffVisitor = IrConformanceDiffVisitor()
) {

    /**
     * Convenience constructor creating a [ConformanceDiffEngine] backed by a default
     * [IrConformanceDiffVisitor] configured with [nodePairEvaluator] (such as a `CompositeRuleEngine`).
     *
     * @param nodePairEvaluator Evaluator invoked for each matched `(figma, compose)` node pair.
     */
    constructor(
        nodePairEvaluator: NodePairEvaluator
    ) : this(IrConformanceDiffVisitor(nodePairEvaluator = nodePairEvaluator))

    /**
     * Compares [figmaTree] against [composeTree] under [context] and returns an immutable,
     * deterministic list of [LayoutDiagnostic] findings.
     *
     * Any pre-diff warnings in `ValidationContext.preDiffWarnings` are mapped once per diff run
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
    ): List<LayoutDiagnostic> = check(figmaTree, composeTree, context).diagnostics

    /**
     * Compares [figmaTree] against [composeTree] like [diff], and also returns the values of matched
     * pairs that were not compared, e.g. a colour whose theme token could not be read.
     *
     * Each call uses a new [NotComparedCollector], so runs stay isolated also when the same [context]
     * is reused, e.g. by `--watch`.
     *
     * @param figmaTree Root node of the normalized canonical Figma IR tree.
     * @param composeTree Root node of the normalized canonical Compose IR tree.
     * @param context Validation parameters including numerical tolerance and pre-diff warnings.
     * @return The findings and the values that were not compared.
     */
    fun check(
        figmaTree: LayoutNode,
        composeTree: LayoutNode,
        context: ValidationContext = ValidationContext()
    ): DiffReport {
        val collector = DiagnosticCollector()
        val runContext = context.copy(run = context.run.copy(notCompared = NotComparedCollector()))
        visitor.visit(
            figma = figmaTree,
            compose = composeTree,
            context = runContext,
            collector = collector
        )
        collector.addAllInterleaved(PreDiffDiagnosticMapper.mapAll(context.run.preDiffWarnings))
        return DiffReport(collector.diagnostics(), runContext.run.notCompared.values())
    }
}
