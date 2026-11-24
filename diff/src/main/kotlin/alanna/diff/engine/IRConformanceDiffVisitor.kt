package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode

/**
 * Functional extension hook invoked by [IRConformanceDiffVisitor] for every matched
 * `(figma, compose)` node pair during synchronous traversal.
 *
 * Allows rule engines (such as the upcoming `CompositeRuleEngine`) to evaluate decoupled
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

/**
 * External Visitor implementing Terence Parr's Pattern 13 (*External Visitor*, A.21 §3)
 * for synchronous lock-step traversal of canonical Figma IR and Compose IR trees.
 *
 * Responsibilities:
 * - Unwraps root and nested [ChoiceNode]s deterministically via [ChoiceBranchSelector].
 * - Matches [RepeatNode] templates against consecutive Figma children with repeat-scoped
 *   diagnostic deduplication and known-count verification.
 * - Traverses container hierarchies recursively, including Figma containers with `direction = Unknown`
 *   (lacking Auto Layout) so child AutoLayout subtrees remain validated without false positives (NFR-07).
 * - Delegates node-pair validation cleanly to [nodePairEvaluator] and records results in [DiagnosticCollector].
 */
class IRConformanceDiffVisitor(
    private val nodePairEvaluator: NodePairEvaluator = NodePairEvaluator.NO_OP,
    private val childAlignmentStrategy: ChildAlignmentStrategy = SequentialChildAlignmentStrategy(),
    private val choiceBranchSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatNodeMatcher: RepeatNodeMatcher = RepeatNodeMatcher()
) {

    /**
     * Synchronously traverses [figma] and [compose] under [context], collecting all emitted
     * [LayoutDiagnostic] findings into [collector].
     *
     * @param figma Root or subtree node from canonical Figma IR.
     * @param compose Root or subtree node from canonical Compose IR.
     * @param context Active validation context.
     * @param collector Mutable diagnostic accumulator for the current run.
     */
    fun visit(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        when (compose) {
            is ChoiceNode -> visitSingleChoice(figma, compose, context, collector)
            is RepeatNode -> visitSingleRepeat(figma, compose, context, collector)
            else -> visitConcretePair(figma, compose, context, collector)
        }
    }

    /**
     * Resolves a [ChoiceNode] at the current visit target and descends into the selected branch.
     */
    private fun visitSingleChoice(
        figma: LayoutNode,
        choice: ChoiceNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        val selectedBranch = choiceBranchSelector.selectForSingleNode(figma, choice)
        when (selectedBranch.nodes.size) {
            0 -> Unit
            1 -> visit(figma, selectedBranch.nodes.single(), context, collector)
            else -> {
                if (figma is ContainerNode) {
                    val childContext = context.withParent(figma.direction, figma.name ?: choice.name)
                    visitAlignedChildren(figma, figma.children, selectedBranch.nodes, childContext, collector)
                } else {
                    visit(figma, selectedBranch.nodes.first(), context, collector)
                }
            }
        }
    }

    /**
     * Resolves a [RepeatNode] when it appears directly as the visit target (e.g. a top-level loop).
     */
    private fun visitSingleRepeat(
        figma: LayoutNode,
        repeat: RepeatNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        if (figma is ContainerNode) {
            val match = repeatNodeMatcher.match(
                repeat = repeat,
                remainingFigma = figma.children,
                followingCompose = emptyList()
            )
            val childContext = context.withParent(figma.direction, figma.name ?: repeat.name)
            visitMatchedRepeat(figma, repeat, match.matchedGroups, childContext, collector)
        } else {
            val head = repeat.nodes.firstOrNull() ?: return
            visit(figma, head, context, collector)
        }
    }

    /**
     * Evaluates a matched pair of concrete IR nodes and recursively aligns children when both
     * sides are [ContainerNode]s.
     */
    private fun visitConcretePair(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        collector.addAll(nodePairEvaluator.evaluate(figma, compose, context))

        if (figma is ContainerNode && compose is ContainerNode) {
            // Continue into children even when figma.direction is Unknown (non-AutoLayout frame)
            // so nested AutoLayout subtrees are still validated while axis rules skip Unknown fields.
            val containerLabel = figma.name ?: compose.name
            val childContext = context.withParent(figma.direction, containerLabel)
            visitAlignedChildren(figma, figma.children, compose.children, childContext, collector)
        }
    }

    /**
     * Aligns children of a container pair using [childAlignmentStrategy] and visits each matched
     * pair or repeat group in deterministic order.
     */
    private fun visitAlignedChildren(
        parentFigma: ContainerNode,
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        childContext: ValidationContext,
        collector: DiagnosticCollector
    ) {
        val steps = childAlignmentStrategy.align(figmaChildren, composeChildren)
        for (step in steps) {
            when (step) {
                is ChildAlignmentStep.MatchedPair ->
                    visit(step.figma, step.compose, childContext, collector)
                is ChildAlignmentStep.MatchedRepeat ->
                    visitMatchedRepeat(parentFigma, step.repeat, step.figmaGroups, childContext, collector)
                is ChildAlignmentStep.SkippedOptionalCompose,
                is ChildAlignmentStep.UnmatchedFigma,
                is ChildAlignmentStep.UnmatchedCompose -> Unit
            }
        }
    }

    /**
     * Validates all matched Figma iteration groups against [repeat]'s template nodes,
     * deduplicating identical diagnostics within this repeat scope and checking known counts.
     */
    private fun visitMatchedRepeat(
        parentFigma: ContainerNode,
        repeat: RepeatNode,
        matchedGroups: List<List<LayoutNode>>,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        // Verify exact repetition count only when Compose statically knows the count (skip Unknown per NFR-07)
        val knownCount = (repeat.count as? IrValue.Known)?.value
        if (knownCount != null && matchedGroups.size != knownCount) {
            collector.add(
                LayoutDiagnostic(
                    ruleId = RULE_REPEAT_COUNT_MISMATCH,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected $knownCount repeated item(s) from Compose loop, but found ${matchedGroups.size} matching item(s) in Figma.",
                    expected = knownCount.toString(),
                    actual = matchedGroups.size.toString(),
                    sourceLocation = repeat.sourceLocation,
                    figmaNodeId = parentFigma.id,
                    figmaNodeName = parentFigma.name
                )
            )
        }

        val seenKeys = LinkedHashSet<DiagnosticCollector.DiagnosticKey>()
        val template = repeat.nodes

        for (group in matchedGroups) {
            val iterationCollector = DiagnosticCollector()
            for (i in template.indices) {
                visit(group[i], template[i], context, iterationCollector)
            }
            collector.addAllDeduplicated(iterationCollector.diagnostics(), seenKeys)
        }
    }

    companion object {
        /** Diagnostic rule ID emitted when a statically known repeat count disagrees with matched Figma items. */
        const val RULE_REPEAT_COUNT_MISMATCH: String = "REPEAT_COUNT_MISMATCH"
    }
}
