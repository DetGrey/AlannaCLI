package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.NodeSimilarityScorer.SiblingMatchEvidence
import java.util.Locale
import java.util.RandomAccess
import kotlin.math.abs

/**
 * Strict sequential sibling aligner used for Auto Layout Figma containers (A.21 Rule 5, NFR-06, NFR-07).
 *
 * Aligns children in visual declaration order with 1-element lookahead, [ChoiceNode] splicing,
 * [RepeatNode] grouping, and container cascade protection so incompatible containers are reported
 * unmatched rather than paired blindly.
 */
internal class SequentialChildAligner(
    private val choiceSelector: ChoiceBranchSelector,
    private val repeatMatcher: RepeatNodeMatcher,
    private val scorer: NodeSimilarityScorer
) {

    /**
     * Aligns [figmaChildren] and [visualCompose] sequentially for pure flow containers, or splits
     * out `isOverlay` (`ABSOLUTE`) Figma children for semantic pairing before running strict
     * sequential alignment on all remaining `AUTO` flow siblings (RC-16).
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param visualCompose Compose children with non-visual residual `Spacer` leaves already removed.
     * @return Deterministic list of alignment steps.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val figma = if (figmaChildren is RandomAccess) figmaChildren else figmaChildren.toList()
        if (figma.any { it.isOverlay }) {
            return alignHybridWithOverlays(figma, visualCompose)
        }
        return alignSequentialOnly(figma, visualCompose)
    }

    /**
     * Pairs Figma `isOverlay` (`ABSOLUTE`) children against the highest-scoring matching Compose
     * siblings regardless of z-order, then aligns all non-overlay flow children strictly sequentially.
     */
    private fun alignHybridWithOverlays(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val expandedCompose = expandChoicesForOverlayContainer(figma, visualCompose)
        val overlayMatchedCompose = BooleanArray(expandedCompose.size)
        val overlayMatchedFigma = BooleanArray(figma.size)
        val overlayPairsByComposeIndex = arrayOfNulls<ChildAlignmentStep.MatchedPair>(expandedCompose.size)

        val candidates = collectOverlayCandidates(figma, expandedCompose)
        for (candidate in candidates) {
            if (overlayMatchedFigma[candidate.figmaIndex] || overlayMatchedCompose[candidate.composeIndex]) {
                continue
            }
            overlayMatchedFigma[candidate.figmaIndex] = true
            overlayMatchedCompose[candidate.composeIndex] = true
            overlayPairsByComposeIndex[candidate.composeIndex] =
                ChildAlignmentStep.MatchedPair(figma[candidate.figmaIndex], expandedCompose[candidate.composeIndex])
        }

        val flowFigma = figma.indices
            .filterNot { figma[it].isOverlay }
            .map { figma[it] }
        val flowCompose = expandedCompose.indices
            .filterNot { overlayMatchedCompose[it] }
            .map { expandedCompose[it] }
        val flowSteps = alignSequentialOnly(flowFigma, flowCompose)

        return buildList {
            for (composeIndex in overlayPairsByComposeIndex.indices) {
                overlayPairsByComposeIndex[composeIndex]?.let(::add)
            }
            addAll(flowSteps)
            for (figmaIndex in figma.indices) {
                if (figma[figmaIndex].isOverlay && !overlayMatchedFigma[figmaIndex]) {
                    add(ChildAlignmentStep.UnmatchedFigma(figma[figmaIndex]))
                }
            }
        }
    }

    /**
     * Expands [ChoiceNode]s against the full Auto Layout container (including overlays) so overlay
     * candidates inside slots (e.g. mode-specific bottom bars in `Scaffold`) participate in matching.
     */
    private fun expandChoicesForOverlayContainer(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<LayoutNode> {
        val expanded = mutableListOf<LayoutNode>()
        val queue = ArrayDeque(visualCompose)
        val figmaSignals = scorer.collectSubtreeSignals(figma)
        var expansions = 0
        while (queue.isNotEmpty()) {
            val head = queue.removeFirst()
            if (head is ChoiceNode && expansions < MAX_OVERLAY_CHOICE_EXPANSIONS) {
                expansions++
                val branch = selectOverlayContainerBranch(head, figma, figmaSignals)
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

    /**
     * Selects the best branch of [choice] without anchoring to `figma[0]`, matching each branch
     * node against its best counterpart anywhere in [figma] plus bounded subtree signal overlap.
     */
    private fun selectOverlayContainerBranch(
        choice: ChoiceNode,
        figma: List<LayoutNode>,
        figmaSignals: NodeSimilarityScorer.SubtreeSignals
    ): ChoiceBranch {
        val hasEmptyAlternative = choice.hasEmptyAlternative
        val candidates = if (choice.isOptional && choice.branches.none { it.nodes.isEmpty() }) {
            choice.branches + ChoiceBranch(emptyList())
        } else {
            choice.branches
        }
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())

        var bestBranch = candidates.first()
        var bestScore = scoreOverlayBranch(bestBranch, figma, figmaSignals, hasEmptyAlternative)
        for (index in 1 until candidates.size) {
            val candidate = candidates[index]
            val score = scoreOverlayBranch(candidate, figma, figmaSignals, hasEmptyAlternative)
            if (score > bestScore) {
                bestScore = score
                bestBranch = candidate
            }
        }
        return bestBranch
    }

    private fun scoreOverlayBranch(
        branch: ChoiceBranch,
        figma: List<LayoutNode>,
        figmaSignals: NodeSimilarityScorer.SubtreeSignals,
        hasEmptyAlternative: Boolean
    ): Int {
        if (branch.nodes.isEmpty()) return 0
        val overlap = scorer.scoreSubtreeOverlap(branch.nodes, figmaSignals)
        if (hasEmptyAlternative && branch.nodes.all { it is ContainerNode } && overlap <= 0) {
            return UNRELATED_OVERLAY_BRANCH_SCORE
        }
        val directBest = branch.nodes.sumOf { branchNode ->
            figma.maxOfOrNull { figmaNode -> scorer.scoreForUnorderedMatch(figmaNode, branchNode) } ?: 0
        }
        return directBest + overlap
    }

    /**
     * Collects candidate matches between `isOverlay` Figma children and Compose siblings, sorted
     * deterministically by highest similarity score, then Compose index, then Figma index.
     * Excludes candidates where a Compose sibling matches a non-overlay Figma sibling strictly better.
     *
     * @param figma Visible children from the Figma parent container.
     * @param compose Expanded visual Compose siblings inside the container.
     * @return Sorted list of qualifying overlay pairing candidates.
     */
    private fun collectOverlayCandidates(
        figma: List<LayoutNode>,
        compose: List<LayoutNode>
    ): List<OverlayPairCandidate> {
        val candidates = mutableListOf<OverlayPairCandidate>()
        for (composeIndex in compose.indices) {
            val composeNode = compose[composeIndex]
            val bestNonOverlayScore = figma.maxOfOrNull { other ->
                if (other.isOverlay) 0 else scoreOverlayCandidate(other, composeNode)
            } ?: 0
            for (figmaIndex in figma.indices) {
                val figmaOverlay = figma[figmaIndex]
                if (!figmaOverlay.isOverlay) continue
                val score = scoreOverlayCandidate(figmaOverlay, composeNode)
                // Do not let an overlay steal a Compose sibling that matches a non-overlay Figma sibling strictly better.
                if (score > 0 && score >= bestNonOverlayScore) {
                    candidates.add(OverlayPairCandidate(figmaIndex, composeIndex, score))
                }
            }
        }
        candidates.sortWith(
            compareByDescending<OverlayPairCandidate> { it.score }
                .thenBy { it.composeIndex }
                .thenBy { it.figmaIndex }
        )
        return candidates
    }

    private fun scoreOverlayCandidate(figmaOverlay: LayoutNode, composeNode: LayoutNode): Int {
        val unorderedScore = scorer.scoreForUnorderedMatch(figmaOverlay, composeNode)
        if (unorderedScore > 0) return unorderedScore
        if (figmaOverlay is ContainerNode && composeNode is ContainerNode) {
            val evidence = scorer.compareSiblings(figmaOverlay, composeNode)
            if (evidence != SiblingMatchEvidence.INCOMPATIBLE_TYPES &&
                evidence != SiblingMatchEvidence.SEMANTIC_CONFLICT &&
                scorer.hasContainerMatchEvidence(figmaOverlay, composeNode)
            ) {
                return scorer.scoreNodePair(figmaOverlay, composeNode)
            }
        }
        return 0
    }

    /**
     * Strict sequential alignment loop for Auto Layout siblings.
     */
    private fun alignSequentialOnly(
        figma: List<LayoutNode>,
        visualCompose: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val compose = ComposeSiblings(visualCompose)
        var figmaIndex = 0

        while (true) {
            when (val head = compose.firstOrNull() ?: break) {
                is ChoiceNode -> {
                    // Splice the winning branch's visual nodes back at the front so they align in order.
                    compose.removeFirst()
                    val selectedBranch = choiceSelector.selectInContainer(
                        choice = head,
                        followingCompose = compose.leadingNodes(ChoiceBranchSelector.LOOKAHEAD_SIBLING_WINDOW),
                        remainingFigma = figma.subList(figmaIndex, figma.size)
                    )
                    compose.prepend(filterVisualComposeNodes(selectedBranch.nodes))
                }

                is RepeatNode -> {
                    // Reserve enough trailing Figma slots for required Compose siblings declared after the loop.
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

                else -> figmaIndex += alignSingleNode(figma, figmaIndex, compose, head, steps)
            }
        }

        // Any remaining Figma children after Compose siblings are exhausted are reported missing.
        for (index in figmaIndex until figma.size) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figma[index]))
        }
        return steps
    }

    /**
     * Aligns the leading non-control-flow [composeNode] at [figmaIndex] using 1-element lookahead
     * and returns the number of Figma children consumed (`0` or `1`).
     */
    private fun alignSingleNode(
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

        // If skipping the current Figma node creates a uniquely stronger match, emit UnmatchedFigma and keep composeNode.
        if (isBetterNeighbor(matchAfterSkippingFigma, currentMatch, matchAfterSkippingCompose)) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figmaNode))
            return 1
        }

        compose.removeFirst()
        // If skipping composeNode creates a uniquely stronger match—or an optional node conflicts—advance Compose only.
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
     * Emits the step(s) for `(figma, compose)`, using the following pair or list ends as replacement
     * evidence while blocking blind `MatchedPair` cascades between conflicting containers with zero overlap.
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
            // Incompatible or semantically conflicting containers without overlap must not descend together.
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
     * carry distinct non-generic names or differ substantially in child count.
     */
    private fun isUnmatchedContainerConflict(
        figma: ContainerNode,
        compose: ContainerNode,
        match: SiblingMatchEvidence
    ): Boolean {
        if (match != SiblingMatchEvidence.SEMANTIC_CONFLICT) return false
        if (scorer.hasContainerMatchEvidence(figma, compose)) return false
        val composeName = compose.name?.trim()?.lowercase(Locale.ROOT)
        val composeHasGenericName = composeName in GENERIC_COMPOSE_CONTAINER_NAMES
        if (!composeHasGenericName) return true
        // Generic Compose containers (e.g. Row) can still pair if their child counts are close.
        return abs(figma.children.size - compose.children.size) > MAX_GENERIC_CONTAINER_CHILD_DELTA
    }

    /**
     * Compares two nullable neighbor nodes, returning `INCOMPATIBLE_TYPES` when either side is absent.
     */
    private fun compareCandidates(figma: LayoutNode?, compose: LayoutNode?): SiblingMatchEvidence {
        if (figma == null || compose == null) return SiblingMatchEvidence.INCOMPATIBLE_TYPES
        return scorer.compareSiblings(figma, compose)
    }

    /**
     * Returns `true` when [candidate] provides uniquely stronger alignment evidence than both
     * [current] and [other], ensuring type-only matches only shift away from incompatible pairs.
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

    /**
     * Tracks unconsumed Compose siblings and their reserved trailing Figma slots as selected choice branches splice in.
     */
    private class ComposeSiblings(children: List<LayoutNode>) {
        private val pending = ArrayDeque<LayoutNode>()
        private val required = ArrayDeque<RequiredSibling>()

        var reservedFigmaSlots: Long = 0
            private set

        init {
            prepend(children)
        }

        /** Returns the next unconsumed Compose sibling without removing it, or `null` if empty. */
        fun firstOrNull(): LayoutNode? = pending.firstOrNull()

        /** Returns the second unconsumed Compose sibling for 1-element lookahead, or `null` if unavailable. */
        fun nextOrNull(): LayoutNode? = pending.getOrNull(1)

        /** Returns the earliest required (non-optional) sibling remaining in the queue, or `null` if none. */
        fun firstRequiredOrNull(): LayoutNode? = required.firstOrNull()?.node

        /** Returns up to [count] leading unconsumed siblings for choice branch lookahead. */
        fun leadingNodes(count: Int): List<LayoutNode> = pending.take(count)

        /**
         * Splices [nodes] to the front of the queue in source order and adds their minimum required Figma slots.
         */
        fun prepend(nodes: List<LayoutNode>) {
            // Iterate backwards with addFirst so nodes keep their original source order at the head of pending.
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
         * Consumes and returns the leading sibling, subtracting its contribution from [reservedFigmaSlots].
         */
        fun removeFirst(): LayoutNode {
            val node = pending.removeFirst()
            if (!node.isOptional) reservedFigmaSlots -= required.removeFirst().slots
            return node
        }

        private data class RequiredSibling(val node: LayoutNode, val slots: Long)
    }

    private data class OverlayPairCandidate(
        val figmaIndex: Int,
        val composeIndex: Int,
        val score: Int
    )

    private companion object {
        private const val MAX_GENERIC_CONTAINER_CHILD_DELTA: Int = 2
        private const val MAX_OVERLAY_CHOICE_EXPANSIONS: Int = 32
        private const val UNRELATED_OVERLAY_BRANCH_SCORE: Int = -1000
    }
}
