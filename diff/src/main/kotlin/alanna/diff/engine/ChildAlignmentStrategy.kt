package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.NodeSimilarityScorer.SiblingMatchEvidence
import java.util.RandomAccess

/**
 * Atomic alignment step produced when synchronizing a Figma container's children
 * against a Compose container's children.
 */
sealed interface ChildAlignmentStep {

    /** A 1:1 matched pair of concrete Figma and Compose child nodes. */
    data class MatchedPair(
        val figma: LayoutNode,
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /**
     * Incompatible nodes occupying the same sibling position, supported by the next pair or list ends.
     */
    data class TypeMismatch(
        val figma: LayoutNode,
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /** A Compose [RepeatNode] matched against zero or more consecutive Figma node groups. */
    data class MatchedRepeat(
        val repeat: RepeatNode,
        val figmaGroups: List<List<LayoutNode>>
    ) : ChildAlignmentStep

    /** An optional Compose child (`isOptional == true`) skipped because Figma reflects the absent state. */
    data class SkippedOptionalCompose(
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /** A Figma child node with no corresponding Compose child at this alignment position. */
    data class UnmatchedFigma(
        val figma: LayoutNode
    ) : ChildAlignmentStep

    /** A required Compose child node with no corresponding Figma child at this alignment position. */
    data class UnmatchedCompose(
        val compose: LayoutNode
    ) : ChildAlignmentStep
}

/**
 * Pluggable strategy for aligning a Figma container's child list with a Compose container's child list.
 *
 * Decouples [IRConformanceDiffVisitor] from child-matching heuristics.
 */
fun interface ChildAlignmentStrategy {

    /**
     * Aligns [figmaChildren] against [composeChildren] into an ordered sequence of [ChildAlignmentStep]s.
     *
     * @param figmaChildren Ordered visible children from a Figma [alanna.core.ir.ContainerNode].
     * @param composeChildren Ordered children from a Compose [alanna.core.ir.ContainerNode].
     * @return Deterministic list of alignment steps covering every input child.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep>
}

/**
 * Aligns concrete siblings with one-element lookahead, expanding [ChoiceNode] branches and
 * matching [RepeatNode] groups in deterministic order (A.21 Rule 5).
 */
class SequentialChildAlignmentStrategy(
    private val choiceSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatMatcher: RepeatNodeMatcher = RepeatNodeMatcher(),
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) : ChildAlignmentStrategy {

    /**
     * Aligns [figmaChildren] and [composeChildren] sequentially. Each step advances at least
     * one side or replaces the leading choice with its selected branch.
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        val compose = ComposeSiblings(composeChildren)
        var figmaIndex = 0

        while (true) {
            when (val head = compose.firstOrNull() ?: break) {
                is ChoiceNode -> {
                    compose.removeFirst()
                    val selectedBranch = choiceSelector.selectInContainer(
                        choice = head,
                        followingCompose = compose.leadingNodes(ChoiceBranchSelector.LOOKAHEAD_SIBLING_WINDOW),
                        remainingFigma = figma.subList(figmaIndex, figma.size)
                    )
                    compose.prepend(selectedBranch.nodes)
                }

                is RepeatNode -> {
                    compose.removeFirst()
                    val match = repeatMatcher.match(
                        repeat = head,
                        remainingFigma = figma.subList(figmaIndex, figma.size),
                        requiredTrailingSlots = compose.reservedFigmaSlots,
                        nextRequiredSibling = compose.firstRequiredOrNull()
                    )
                    steps.add(ChildAlignmentStep.MatchedRepeat(head, match.matchedGroups))
                    figmaIndex += match.consumedFigmaCount
                }

                else -> figmaIndex += alignConcrete(figma, figmaIndex, compose, head, steps)
            }
        }

        for (index in figmaIndex until figma.size) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figma[index]))
        }
        return steps
    }

    /**
     * Aligns the leading concrete Compose node and returns the number of Figma nodes consumed.
     */
    private fun alignConcrete(
        figma: List<LayoutNode>,
        figmaIndex: Int,
        compose: ComposeSiblings,
        composeNode: LayoutNode,
        steps: MutableList<ChildAlignmentStep>
    ): Int {
        val figmaNode = figma.getOrNull(figmaIndex)
        if (figmaNode == null) {
            steps.add(unmatchedComposeStep(compose.removeFirst()))
            return 0
        }

        val nextFigma = figma.getOrNull(figmaIndex + 1)
        val nextCompose = compose.nextOrNull()
        val currentMatch = scorer.compareSiblings(figmaNode, composeNode)
        val matchAfterSkippingCompose = compareCandidates(figmaNode, nextCompose)
        val matchAfterSkippingFigma = compareCandidates(nextFigma, composeNode)

        if (isBetterNeighbor(matchAfterSkippingFigma, currentMatch, matchAfterSkippingCompose)) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figmaNode))
            return 1
        }

        compose.removeFirst()
        if (isBetterNeighbor(matchAfterSkippingCompose, currentMatch, matchAfterSkippingFigma) ||
            (composeNode.isOptional && !currentMatch.isCompatibleWithoutConflict)
        ) {
            steps.add(unmatchedComposeStep(composeNode))
            return 0
        }

        appendStepsForCurrentPosition(steps, figmaNode, composeNode, currentMatch, nextFigma, nextCompose)
        return 1
    }

    /**
     * Emits the steps for this position, using the following pair or two list ends as evidence of replacement.
     */
    private fun appendStepsForCurrentPosition(
        steps: MutableList<ChildAlignmentStep>,
        figma: LayoutNode,
        compose: LayoutNode,
        match: SiblingMatchEvidence,
        nextFigma: LayoutNode?,
        nextCompose: LayoutNode?
    ) {
        when {
            match != SiblingMatchEvidence.INCOMPATIBLE_TYPES ->
                steps.add(ChildAlignmentStep.MatchedPair(figma, compose))
            (nextFigma == null && nextCompose == null) ||
                compareCandidates(nextFigma, nextCompose).isCompatibleWithoutConflict ->
                steps.add(ChildAlignmentStep.TypeMismatch(figma, compose))
            else -> {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(ChildAlignmentStep.UnmatchedCompose(compose))
            }
        }
    }

    private fun compareCandidates(figma: LayoutNode?, compose: LayoutNode?): SiblingMatchEvidence {
        if (figma == null || compose == null) return SiblingMatchEvidence.INCOMPATIBLE_TYPES
        return scorer.compareSiblings(figma, compose)
    }

    /**
     * Requires one uniquely stronger neighbor. A type-only candidate can restore alignment
     * after a type mismatch, while shifting an already compatible pair requires semantic evidence.
     */
    private fun isBetterNeighbor(
        candidate: SiblingMatchEvidence,
        current: SiblingMatchEvidence,
        other: SiblingMatchEvidence
    ): Boolean {
        val canRealign = candidate.hasSemanticMatch ||
            (current == SiblingMatchEvidence.INCOMPATIBLE_TYPES && candidate == SiblingMatchEvidence.TYPE_ONLY)
        return canRealign && candidate > maxOf(current, other)
    }

    private fun unmatchedComposeStep(compose: LayoutNode): ChildAlignmentStep =
        if (compose.isOptional) ChildAlignmentStep.SkippedOptionalCompose(compose)
        else ChildAlignmentStep.UnmatchedCompose(compose)

    /**
     * Tracks unconsumed Compose siblings and their required Figma slots as selected branches are spliced in.
     */
    private class ComposeSiblings(children: List<LayoutNode>) {
        private val pending = ArrayDeque<LayoutNode>()
        private val required = ArrayDeque<RequiredSibling>()

        var reservedFigmaSlots: Long = 0
            private set

        init {
            prepend(children)
        }

        fun firstOrNull(): LayoutNode? = pending.firstOrNull()

        fun nextOrNull(): LayoutNode? = pending.getOrNull(1)

        fun firstRequiredOrNull(): LayoutNode? = required.firstOrNull()?.node

        fun leadingNodes(count: Int): List<LayoutNode> = pending.take(count)

        /**
         * Splices the selected branch in source order and accounts for each new node once.
         */
        fun prepend(nodes: List<LayoutNode>) {
            val iterator = nodes.listIterator(nodes.size)
            while (iterator.hasPrevious()) {
                val node = iterator.previous()
                pending.addFirst(node)
                if (!node.isOptional) {
                    val slots = RepeatNodeMatcher.minimumRequiredSlots(node)
                    required.addFirst(RequiredSibling(node, slots))
                    reservedFigmaSlots += slots
                }
            }
        }

        /**
         * Consumes the head and removes its contribution to the trailing repeat reservation.
         */
        fun removeFirst(): LayoutNode {
            val node = pending.removeFirst()
            if (!node.isOptional) reservedFigmaSlots -= required.removeFirst().slots
            return node
        }

        private data class RequiredSibling(val node: LayoutNode, val slots: Long)
    }
}
