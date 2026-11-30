package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectDirectSuggestedTokenWarnings

/**
 * Walks the Figma and Compose layout trees together (Terence Parr's External Visitor,
 * Pattern 13, A.21 §3).
 *
 * Uses [ChoiceBranchSelector] to pick the same branch for the same inputs, whether the choice
 * is at the root or inside the tree. Matches [RepeatNode] templates to consecutive Figma
 * children, checks the repeat count when it is known, and reports each finding once per repeat.
 *
 * Uses a stack of pending work to handle deep trees. It also checks children inside Figma
 * frames without Auto Layout, where the direction is unknown (NFR-07).
 *
 * Calls [nodePairEvaluator] to check node pairs and adds the findings to [DiagnosticCollector].
 */
class IRConformanceDiffVisitor(
    private val nodePairEvaluator: NodePairEvaluator = NodePairEvaluator.NO_OP,
    private val childAlignmentStrategy: ChildAlignmentStrategy = SequentialChildAlignmentStrategy(),
    private val choiceBranchSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatNodeMatcher: RepeatNodeMatcher = RepeatNodeMatcher()
) {

    /**
     * Synchronously traverses [figma] and [compose] using [context], collecting all emitted [LayoutDiagnostic] findings into [collector].
     *
     * @param figma Root or subtree node from canonical Figma IR.
     * @param compose Root or subtree node from canonical Compose IR.
     * @param context Settings and parent information for the layout checks.
     * @param collector Records the findings for this run.
     */
    fun visit(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        collector: DiagnosticCollector
    ) {
        Traversal().run(figma, compose, context, collector)
    }

    /**
     * Holds the work for one visit. Checking a node adds its children to the stack, so the
     * visitor can reach them without making a new method call for every level of the tree.
     */
    private inner class Traversal {
        private val pending = ArrayDeque<() -> Unit>()

        /**
         * Schedules the root pair to the stack and runs the most recently added task until the stack is empty.
         */
        fun run(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val effectiveCompose = unwrapSingleChildRootShell(figma, compose)
            schedulePair(figma, effectiveCompose, context, collector)
            while (pending.isNotEmpty()) {
                pending.removeLast().invoke()
            }
        }

        /**
         * Unwraps single-child Compose root shells (such as `BoxWithConstraints { Scaffold { ... } }`)
         * AND synthetic screen roots wrapping one primary container plus unrelated optional modal/choice
         * siblings (e.g. `Scaffold(...)` + `if (dialog != null) AlertDialog(...)`) up to [MAX_ROOT_UNWRAP_HOPS] times.
         */
        private fun unwrapSingleChildRootShell(
            figma: LayoutNode,
            compose: LayoutNode
        ): LayoutNode {
            if (figma !is ContainerNode || figma.children.size <= 1) return compose
            var current = compose
            repeat(MAX_ROOT_UNWRAP_HOPS) {
                val outer = current as? ContainerNode ?: return current
                val inner = extractUnwrappablePrimaryContainer(figma, outer) ?: return current
                val innerBetterScore = NodeSimilarityScorer.scoreNodePair(figma, inner) >=
                    NodeSimilarityScorer.scoreNodePair(figma, outer)
                val innerExpandsSiblings = inner.children.size > 1 && outer.style == StyleProperties()
                if (!innerBetterScore && !innerExpandsSiblings) return current
                current = inner
            }
            return current
        }

        /**
         * Returns the primary inner container when [outer] is either a single-child wrapper OR
         * a synthetic unstyled function root with one primary container and optional overlay/modal
         * siblings that have no semantic match in [figma].
         */
        private fun extractUnwrappablePrimaryContainer(
            figma: ContainerNode,
            outer: ContainerNode
        ): ContainerNode? {
            if (outer.children.size == 1) {
                return outer.children.single() as? ContainerNode
            }
            if (outer.style != StyleProperties()) return null
            if (outer.padding != IrValue.Known(PaddingValues()) && outer.padding != IrValue.Absent) {
                return null
            }

            var primary: ContainerNode? = null
            val optionalSiblings = mutableListOf<LayoutNode>()
            for (child in outer.children) {
                if (child is LeafNode && child.kind == LeafKind.SPACER) continue
                // Partition children into optional dialog/choice siblings vs. the single primary container.
                when (child) {
                    is ChoiceNode if child.hasEmptyAlternative -> optionalSiblings.add(child)
                    is ContainerNode if child.isOptional -> optionalSiblings.add(child)
                    is ContainerNode if primary == null -> primary = child
                    else -> return null
                }
            }

            if (primary == null || optionalSiblings.isEmpty()) return null
            if (primary.name != "Scaffold" && primary.children.size < 2) return null
            if (hasOptionalSiblingSemanticMatch(figma, primary, optionalSiblings)) return null
            return primary
        }

        /**
         * Returns true when any direct child of [figma] shares stronger semantic signals (known texts
         * or non-generic layer names) with an optional sibling than with [primary] itself, preventing
         * false modal detection on shared button/form labels or unrelated `RepeatNode` structures (RC-16).
         *
         * @param figma Top-level Figma container whose direct children are inspected.
         * @param primary Primary Compose container candidate (e.g. `Scaffold`).
         * @param optionalSiblings Optional Compose siblings or modal choices alongside [primary].
         * @return `true` when at least one Figma child belongs semantically to an optional sibling rather than [primary].
         */
        private fun hasOptionalSiblingSemanticMatch(
            figma: ContainerNode,
            primary: ContainerNode,
            optionalSiblings: List<LayoutNode>
        ): Boolean {
            for (figmaChild in figma.children) {
                val childSignals = NodeSimilarityScorer.collectSubtreeSignals(listOf(figmaChild))
                // Skip children with no semantic text or non-generic name signals (pure structural containers).
                if (childSignals.texts.isEmpty() && childSignals.names.isEmpty()) continue
                val primaryScore = NodeSimilarityScorer.scoreSemanticSubtreeOverlap(listOf(primary), childSignals)
                val bestOptionalScore = optionalSiblings.maxOfOrNull { sibling ->
                    NodeSimilarityScorer.scoreSemanticSubtreeOverlap(listOf(sibling), childSignals)
                } ?: 0
                if (bestOptionalScore > 0 && bestOptionalScore > primaryScore) {
                    return true
                }
            }
            return false
        }

        /**
         * Schedules a pair to the stack. When its turn comes, pick a branch, match a repeat, or check
         * the nodes directly, depending on the Compose node.
         */
        private fun schedulePair(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            pending.addLast {
                when (compose) {
                    is ChoiceNode -> visitSingleChoice(figma, compose, context, collector)
                    is RepeatNode -> visitSingleRepeat(figma, compose, context, collector)
                    else -> visitConcretePair(figma, compose, context, collector)
                }
            }
        }

        /**
         * Picks the [ChoiceNode] branch that best matches the Figma node and adds its work to the stack.
         */
        private fun visitSingleChoice(
            figma: LayoutNode,
            choice: ChoiceNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val branch = choiceBranchSelector.selectForSingleNode(figma, choice).nodes
            if (branch.isEmpty()) return
            if (branch.size == 1 || figma !is ContainerNode) {
                schedulePair(figma, branch.first(), context, collector)
                return
            }
            scheduleAlignedChildren(figma, choice, branch, context, collector)
        }

        /**
         * Resolves a [RepeatNode] when it appears directly as the target (e.g. a top-level loop).
         * Match the template against the container's children or use its first node for a single Figma node.
         */
        private fun visitSingleRepeat(
            figma: LayoutNode,
            repeat: RepeatNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            if (figma is ContainerNode) {
                val match = repeatNodeMatcher.match(repeat, figma.children, emptyList())
                val childContext = context.withParent(
                    direction = figma.direction,
                    containerLabel = figma.name ?: repeat.name,
                    siblingCount = figma.children.size
                )
                scheduleMatchedRepeat(figma, repeat, match.matchedGroups, childContext, collector)
            } else {
                val head = repeat.nodes.firstOrNull() ?: return
                schedulePair(figma, head, context, collector)
            }
        }

        /**
         * Checks the Figma node against a Compose layout node such as text, an icon, or a container.
         * Pairs with a Compose choice or repeat are handled before reaching this method.
         * If both nodes are containers, aligns their children first so wrapper-unwrapping metadata
         * can suppress false root child-count mismatches on non-AutoLayout Figma frames.
         */
        private fun visitConcretePair(
            figma: LayoutNode,
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            emitActiveSuggestedTokenWarnings(compose, context, collector)
            if (figma is ContainerNode && compose is ContainerNode) {
                val alignment = childAlignmentStrategy.alignWithMetadata(
                    figmaChildren = figma.children,
                    composeChildren = compose.children,
                    figmaDirection = figma.direction
                )
                val evaluationContext = if (alignment.unwrappedComposeWrappers) {
                    context.copy(skipChildCountCheck = true)
                } else {
                    context
                }
                collector.addAll(nodePairEvaluator.evaluate(figma, compose, evaluationContext))
                scheduleAlignedSteps(figma, compose, alignment.steps, context, collector)
                return
            }
            collector.addAll(nodePairEvaluator.evaluate(figma, compose, context))
        }

        /**
         * Emits `SUGGESTED_DIMENSION_TOKEN_WARNING` diagnostics only for Compose nodes actually
         * visited in the active branch, skipping any warning already supplied in [ValidationContext].
         */
        private fun emitActiveSuggestedTokenWarnings(
            compose: LayoutNode,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val warnings = compose.collectDirectSuggestedTokenWarnings()
            if (warnings.isEmpty()) return
            val existingPreDiffWarnings = context.preDiffWarnings
                .filterIsInstance<PreDiffWarning.SuggestedDimensionToken>()
                .toSet()
            for (warning in warnings) {
                if (warning !in existingPreDiffWarnings) {
                    collector.add(PreDiffDiagnosticMapper.map(warning))
                }
            }
        }

        /**
         * Aligns and schedules the children of a container pair onto the stack in reverse order.
         */
        private fun scheduleAlignedChildren(
            parentFigma: ContainerNode,
            parentCompose: LayoutNode,
            composeChildren: List<LayoutNode>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val steps = childAlignmentStrategy.align(parentFigma.children, composeChildren, parentFigma.direction)
            scheduleAlignedSteps(parentFigma, parentCompose, steps, context, collector)
        }

        /**
         * Pushes precomputed [steps] to the stack in reverse order so the earliest sibling is visited first.
         */
        private fun scheduleAlignedSteps(
            parentFigma: ContainerNode,
            parentCompose: LayoutNode,
            steps: List<ChildAlignmentStep>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val childContext = context.withParent(
                direction = parentFigma.direction,
                containerLabel = parentFigma.name ?: parentCompose.name,
                siblingCount = parentFigma.children.size
            )
            val iterator = steps.listIterator(steps.size)
            while (iterator.hasPrevious()) {
                when (val step = iterator.previous()) {
                    is ChildAlignmentStep.MatchedPair ->
                        schedulePair(step.figma, step.compose, childContext, collector)
                    is ChildAlignmentStep.MatchedRepeat -> pending.addLast {
                        scheduleMatchedRepeat(parentFigma, step.repeat, step.figmaGroups, childContext, collector)
                    }
                    is ChildAlignmentStep.TypeMismatch -> pending.addLast {
                        collector.add(buildTypeMismatch(step.figma, step.compose))
                    }
                    is ChildAlignmentStep.UnmatchedFigma -> pending.addLast {
                        collector.add(buildMissingNode(step.figma, parentCompose))
                    }
                    is ChildAlignmentStep.UnmatchedCompose -> pending.addLast {
                        collector.add(buildExtraNode(parentFigma, step.compose))
                    }
                    is ChildAlignmentStep.SkippedOptionalCompose -> Unit
                }
            }
        }

        /**
         * Checks the repeat count when it is known, then adds each group to the stack for checking.
         * The groups share a set of findings already reported for this repeat.
         */
        private fun scheduleMatchedRepeat(
            parentFigma: ContainerNode,
            repeat: RepeatNode,
            matchedGroups: List<List<LayoutNode>>,
            context: ValidationContext,
            collector: DiagnosticCollector
        ) {
            val knownCount = repeat.count.knownValue()
            if (knownCount != null && matchedGroups.size != knownCount) {
                collector.add(
                    LayoutDiagnostic(
                        ruleId = RULE_REPEAT_COUNT_MISMATCH,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Expected $knownCount repeated item(s) from Compose loop, but found ${matchedGroups.size} matching item(s) in Figma.",
                        expected = knownCount.toString(),
                        actual = matchedGroups.size.toString()
                    ).withNodes(parentFigma, repeat)
                )
            }

            val seenKeys = LinkedHashSet<DiagnosticCollector.DiagnosticKey>()
            for (groupIndex in matchedGroups.indices.reversed()) {
                val group = matchedGroups[groupIndex]
                pending.addLast {
                    val iterationCollector = DiagnosticCollector()
                    // Add the merge first so all node checks in this group run before it.
                    pending.addLast {
                        collector.addAllDeduplicated(iterationCollector.diagnostics(), seenKeys)
                    }
                    val template = repeat.nodes.listIterator(repeat.nodes.size)
                    while (template.hasPrevious()) {
                        val node = template.previous()
                        schedulePair(group[template.nextIndex()], node, context, iterationCollector)
                    }
                }
            }
        }
    }

    private fun buildTypeMismatch(figma: LayoutNode, compose: LayoutNode): LayoutDiagnostic {
        val expected = describeType(figma)
        val actual = describeType(compose)
        return LayoutDiagnostic(
            ruleId = RULE_NODE_TYPE_MISMATCH,
            severity = DiagnosticSeverity.ERROR,
            message = "Expected a Figma $expected node, but found a Compose $actual node at this position.",
            expected = expected,
            actual = actual
        ).withNodes(figma, compose)
    }

    private fun buildMissingNode(figma: LayoutNode, parentCompose: LayoutNode): LayoutDiagnostic {
        val expected = describeNode(figma)
        return LayoutDiagnostic(
            ruleId = RULE_MISSING_NODE_ERROR,
            severity = DiagnosticSeverity.ERROR,
            message = "Figma child $expected has no matching Compose node.",
            expected = expected
        ).withNodes(figma, parentCompose)
    }

    private fun buildExtraNode(parentFigma: ContainerNode, compose: LayoutNode): LayoutDiagnostic {
        val actual = describeNode(compose)
        return LayoutDiagnostic(
            ruleId = RULE_EXTRA_NODE_WARNING,
            severity = DiagnosticSeverity.WARNING,
            message = "Compose child $actual has no matching Figma node.",
            actual = actual
        ).withNodes(parentFigma, compose)
    }

    private fun describeNode(node: LayoutNode): String {
        val label = (node as? TextNode)?.text?.ifBlank { null } ?: node.name
        val type = describeType(node)
        return if (label.isNullOrBlank()) type else "'$label' ($type)"
    }

    private fun describeType(node: LayoutNode): String = when (node) {
        is ContainerNode -> "container"
        is TextNode -> "text"
        is LeafNode -> "leaf (${node.kind.name})"
        is ChoiceNode -> "choice"
        is RepeatNode -> "repeat"
    }

    companion object {
        private const val MAX_ROOT_UNWRAP_HOPS: Int = 2

        /** Finding recorded when the known Compose repeat count differs from the number of Figma groups. */
        const val RULE_REPEAT_COUNT_MISMATCH: String = "REPEAT_COUNT_MISMATCH"

        /** Finding recorded when a Compose child has no matching Figma child. */
        const val RULE_EXTRA_NODE_WARNING: String = "EXTRA_NODE_WARNING"

        /** Finding recorded when a Figma child has no matching Compose child. */
        const val RULE_MISSING_NODE_ERROR: String = "MISSING_NODE_ERROR"

        /** Finding recorded when children at the same matched position have incompatible types. */
        const val RULE_NODE_TYPE_MISMATCH: String = "NODE_TYPE_MISMATCH"
    }
}
