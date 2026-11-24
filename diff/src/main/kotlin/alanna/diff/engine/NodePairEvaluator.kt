package alanna.diff.engine

import alanna.core.ir.LayoutNode

/**
 * Functional extension hook invoked by [IRConformanceDiffVisitor] for every matched
 * `(figma, compose)` node pair during synchronous traversal.
 *
 * Allows rule engines (such as `CompositeRuleEngine`) to evaluate decoupled
 * validation rules without coupling traversal logic to individual rule implementations (A.19 §4.1).
 */
fun interface NodePairEvaluator {

    /**
     * Evaluates a matched pair of canonical IR nodes under [context].
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context containing tolerances, pre-diff warnings, and parent info.
     * @return Diagnostics emitted for this pair (empty if conforming).
     */
    fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic>

    companion object {
        /** Default no-op evaluator used when running structural traversal without external rules. */
        val NO_OP: NodePairEvaluator = NodePairEvaluator { _, _, _ -> emptyList() }
    }
}