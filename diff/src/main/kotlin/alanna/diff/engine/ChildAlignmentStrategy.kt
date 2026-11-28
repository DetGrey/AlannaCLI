package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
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
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @return Deterministic list of alignment steps covering every input child.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep>

    /**
     * Aligns [figmaChildren] against [composeChildren] using the Figma parent's [figmaDirection]
     * to distinguish ordered Auto Layout containers from z-ordered frames without Auto Layout.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @param figmaDirection Layout direction of the parent Figma container.
     * @return Deterministic list of alignment steps covering every visible input child.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): List<ChildAlignmentStep> = align(figmaChildren, composeChildren)
}

/**
 * Two-track sibling alignment strategy (A.21 Rule 5, NFR-06, NFR-07):
 * - **Auto Layout (`figmaDirection` is [IrValue.Known]):** Strict sequential alignment with
 *   1-element lookahead, [ChoiceNode] splicing, [RepeatNode] grouping, and cascade protection
 *   against pairing incompatible containers.
 * - **Non-AutoLayout (`figmaDirection` is [IrValue.Unknown]):** Deterministic best-match pairing
 *   handling z-order layer ordering without triggering cascading errors.
 *
 * Non-visual residual `Spacer` leaves are excluded from sibling matching on both tracks.
 */
class SequentialChildAlignmentStrategy(
    private val choiceSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatMatcher: RepeatNodeMatcher = RepeatNodeMatcher(),
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) : ChildAlignmentStrategy {

    /**
     * Aligns [figmaChildren] and [composeChildren] sequentially after filtering non-visual spacers.
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep> =
        alignSequential(figmaChildren, filterVisualComposeNodes(composeChildren))

    /**
     * Selects sequential alignment for Auto Layout containers and deterministic unordered best-match
     * alignment for Figma frames lacking Auto Layout (`direction` is [IrValue.Unknown]).
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): List<ChildAlignmentStep> {
        val visualCompose = filterVisualComposeNodes(composeChildren)
        return when (figmaDirection) {
            is IrValue.Unknown -> alignUnordered(figmaChildren, visualCompose)
            is IrValue.Known, IrValue.Absent -> alignSequential(figmaChildren, visualCompose)
        }
    }

    private fun filterVisualComposeNodes(composeChildren: List<LayoutNode>): List<LayoutNode> =
        composeChildren.filterNot { it is LeafNode && it.kind == LeafKind.SPACER }

    private fun alignSequential(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        val compose = ComposeSiblings(visualCompose)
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
                    compose.prepend(filterVisualComposeNodes(selectedBranch.nodes))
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
     * Deterministic best-match pairing for non-AutoLayout Figma frames whose children follow
     * z-order layer stacking rather than visual top-to-bottom order.
     */
    private fun alignUnordered(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        val resolvedCompose = expandUnorderedChoices(figma, visualCompose)

        val matchedFigma = BooleanArray(figma.size)
        val matchedStepsByComposeIndex = arrayOfNulls<ChildAlignmentStep>(resolvedCompose.size)

        val candidates = collectUnorderedCandidates(figma, resolvedCompose)
        for (candidate in candidates) {
            if (matchedFigma[candidate.figmaIndex] || matchedStepsByComposeIndex[candidate.composeIndex] != null) {
                continue
            }
            matchedFigma[candidate.figmaIndex] = true
            matchedStepsByComposeIndex[candidate.composeIndex] =
                ChildAlignmentStep.MatchedPair(figma[candidate.figmaIndex], resolvedCompose[candidate.composeIndex])
        }

        // Match any RepeatNodes against contiguous runs of still-unmatched Figma siblings
        for (composeIndex in resolvedCompose.indices) {
            val node = resolvedCompose[composeIndex]
            if (node !is RepeatNode || matchedStepsByComposeIndex[composeIndex] != null) continue
            val remainingFigmaIndices = figma.indices.filter { !matchedFigma[it] }
            val remainingFigmaNodes = remainingFigmaIndices.map { figma[it] }
            val match = repeatMatcher.match(
                repeat = node,
                remainingFigma = remainingFigmaNodes,
                requiredTrailingSlots = 0L,
                nextRequiredSibling = null
            )
            for (consumedOffset in 0 until match.consumedFigmaCount) {
                matchedFigma[remainingFigmaIndices[consumedOffset]] = true
            }
            matchedStepsByComposeIndex[composeIndex] = ChildAlignmentStep.MatchedRepeat(node, match.matchedGroups)
        }

        val steps = mutableListOf<ChildAlignmentStep>()
        for (composeIndex in resolvedCompose.indices) {
            val step = matchedStepsByComposeIndex[composeIndex]
                ?: unmatchedComposeStep(resolvedCompose[composeIndex])
            steps.add(step)
        }
        for (figmaIndex in figma.indices) {
            if (!matchedFigma[figmaIndex]) {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma[figmaIndex]))
            }
        }
        return steps
    }

    private fun expandUnorderedChoices(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<LayoutNode> {
        val expanded = mutableListOf<LayoutNode>()
        val queue = ArrayDeque(visualCompose)
        var expansions = 0
        while (queue.isNotEmpty()) {
            val head = queue.removeFirst()
            if (head is ChoiceNode && expansions < MAX_UNORDERED_CHOICE_EXPANSIONS) {
                expansions++
                val branch = choiceSelector.selectInContainer(
                    choice = head,
                    followingCompose = queue.take(ChoiceBranchSelector.LOOKAHEAD_SIBLING_WINDOW),
                    remainingFigma = figma
                )
                val branchNodes = filterVisualComposeNodes(branch.nodes)
                for (i in branchNodes.indices.reversed()) {
                    queue.addFirst(branchNodes[i])
                }
            } else {
                expanded.add(head)
            }
        }
        return expanded
    }

    private fun collectUnorderedCandidates(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>
    ): List<UnorderedPairCandidate> {
        val candidates = mutableListOf<UnorderedPairCandidate>()
        for (composeIndex in compose.indices) {
            val composeNode = compose[composeIndex]
            if (composeNode is RepeatNode || composeNode is ChoiceNode) continue
            for (figmaIndex in figma.indices) {
                val score = scorer.scoreForUnorderedMatch(figma[figmaIndex], composeNode)
                if (score > 0) {
                    candidates.add(UnorderedPairCandidate(figmaIndex, composeIndex, score))
                }
            }
        }
        // Deterministic ordering: highest score first, then earliest Compose index, then earliest Figma index
        candidates.sortWith(
            compareByDescending<UnorderedPairCandidate> { it.score }
                .thenBy { it.composeIndex }
                .thenBy { it.figmaIndex }
        )
        return candidates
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
     * Emits the steps for this position, using the following pair or two list ends as evidence of replacement,
     * while preventing blind `MatchedPair` cascades between conflicting containers with zero overlap.
     */
    private fun appendStepsForCurrentPosition(
        steps: MutableList<ChildAlignmentStep>,
        figma: LayoutNode,
        compose: LayoutNode,
        match: SiblingMatchEvidence,
        nextFigma: LayoutNode?,
        nextCompose: LayoutNode?
    ) {
        if (figma is ContainerNode && compose is ContainerNode) {
            if (match == SiblingMatchEvidence.INCOMPATIBLE_TYPES || isUnmatchedContainerConflict(figma, compose, match)) {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
                return
            }
        }

        when {
            match != SiblingMatchEvidence.INCOMPATIBLE_TYPES ->
                steps.add(ChildAlignmentStep.MatchedPair(figma, compose))
            (nextFigma == null && nextCompose == null) ||
                compareCandidates(nextFigma, nextCompose).isCompatibleWithoutConflict ->
                steps.add(ChildAlignmentStep.TypeMismatch(figma, compose))
            else -> {
                steps.add(ChildAlignmentStep.UnmatchedFigma(figma))
                steps.add(unmatchedComposeStep(compose))
            }
        }
    }

    /**
     * Rejects pairing two conflicting containers when they lack semantic overlap and either
     * both carry distinct non-generic names or their child trees differ substantially in size.
     */
    private fun isUnmatchedContainerConflict(
        figma: ContainerNode,
        compose: ContainerNode,
        match: SiblingMatchEvidence
    ): Boolean {
        if (match != SiblingMatchEvidence.SEMANTIC_CONFLICT) return false
        if (scorer.hasContainerMatchEvidence(figma, compose)) return false
        val composeName = compose.name?.trim()?.lowercase(java.util.Locale.ROOT)
        val composeHasGenericName = composeName in GENERIC_COMPOSE_CONTAINER_NAMES
        if (!composeHasGenericName) return true
        return kotlin.math.abs(figma.children.size - compose.children.size) > MAX_GENERIC_CONTAINER_CHILD_DELTA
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

    private data class UnorderedPairCandidate(
        val figmaIndex: Int,
        val composeIndex: Int,
        val score: Int
    )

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

    private companion object {
        private const val MAX_UNORDERED_CHOICE_EXPANSIONS: Int = 32
        private const val MAX_GENERIC_CONTAINER_CHILD_DELTA: Int = 2
        private val GENERIC_COMPOSE_CONTAINER_NAMES: Set<String> = setOf("column", "row", "box", "flowrow", "flowcolumn")
    }
}
