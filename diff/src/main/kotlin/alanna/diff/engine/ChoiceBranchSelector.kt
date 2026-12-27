package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode

/**
 * Deterministically selects the best-matching [ChoiceBranch] from a [ChoiceNode] against
 * the concrete Figma IR tree (NFR-06, NFR-07).
 *
 * Supports branches containing 0 (empty alternative), 1, or multiple ordered [LayoutNode]s,
 * as well as optional choices (`ChoiceNode.isOptional == true`). Uses bounded subtree content
 * overlap from [NodeSimilarityScorer] as a deterministic tie-breaker when non-empty branches
 * score identically on leading positions, falling back to declaration order on exact ties.
 */
class ChoiceBranchSelector(
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) {

    /**
     * Selects the best branch when [choice] is matched directly against a single target [figmaNode]
     * without surrounding siblings (e.g. at the tree root, inside a repeat item template, or inside
     * a nested single-node choice branch).
     *
     * @param figmaNode Target Figma IR node to compare each branch against.
     * @param choice [ChoiceNode] from Compose IR.
     * @return The winning [ChoiceBranch] (or an empty branch if `choice.branches` is empty).
     */
    fun selectForSingleNode(
        figmaNode: LayoutNode,
        choice: ChoiceNode
    ): ChoiceBranch = selectBestBranch(
        choice = choice,
        figmaWindow = listOf(figmaNode)
    ) { branch ->
        scoreSingleNodeBranch(figmaNode, branch)
    }

    /**
     * Selects the best branch when [choice] appears inside a container's child list.
     *
     * Evaluates each candidate branch spliced together with [followingCompose] siblings against
     * [remainingFigma] so empty branches (`nodes = []`) win cleanly whenever the remaining
     * siblings align directly with the current Figma position.
     *
     * @param choice The [ChoiceNode] encountered at the current Compose child index.
     * @param followingCompose Compose sibling nodes declared immediately after [choice].
     * @param remainingFigma Unconsumed Figma sibling nodes starting at the current Figma child index.
     * @param hints Compose hints holding the fixed words of text templates.
     * @return The winning [ChoiceBranch] whose nodes will be spliced into the container traversal.
     */
    fun selectInContainer(
        choice: ChoiceNode,
        followingCompose: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hints: ComposeMatchHints = ComposeMatchHints.EMPTY
    ): ChoiceBranch {
        val lookaheadSiblings = followingCompose.take(LOOKAHEAD_SIBLING_WINDOW)
        val figmaWindow = remainingFigma.take(MAX_COMPARISON_WINDOW)
        val candidates = candidateBranches(choice)
        val hasEmptyAlternative = candidates.any { it.nodes.isEmpty() }
        return selectBestBranch(
            candidates = candidates,
            figmaWindow = figmaWindow
        ) { branch ->
            scoreContainerBranch(branch, lookaheadSiblings, remainingFigma, hasEmptyAlternative, hints)
        }
    }

    /**
     * Selects the best branch of [choice] inside unordered (non-AutoLayout) or hybrid overlay
     * containers without anchoring to `figma[0]`, scanning each direct Figma sibling with its own
     * signal budget so large siblings cannot starve smaller overlays or trailing nodes.
     *
     * @param choice [ChoiceNode] whose branches are being evaluated.
     * @param figmaSiblings Visible direct children of the enclosing Figma container.
     * @return The winning [ChoiceBranch] (or an empty branch if `choice.branches` is empty).
     */
    internal fun selectInUnorderedOrOverlayContainer(
        choice: ChoiceNode,
        figmaSiblings: List<LayoutNode>
    ): ChoiceBranch {
        val candidates = candidateBranches(choice)
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())

        val hasEmptyAlternative = candidates.any { it.nodes.isEmpty() }
        val hasCompetingContentBranch = candidates.any { containsVisualContent(it.nodes) }
        val perChildSignals = figmaSiblings.map { scorer.collectSubtreeSignals(listOf(it)) }

        var bestBranch = candidates.first()
        var bestScore = scoreUnorderedOrOverlayBranch(
            bestBranch, figmaSiblings, perChildSignals, hasEmptyAlternative, hasCompetingContentBranch
        )
        for (index in 1 until candidates.size) {
            val candidate = candidates[index]
            val score = scoreUnorderedOrOverlayBranch(
                candidate, figmaSiblings, perChildSignals, hasEmptyAlternative, hasCompetingContentBranch
            )
            if (score > bestScore) {
                bestScore = score
                bestBranch = candidate
            }
        }
        return bestBranch
    }

    /**
     * Scores a candidate [branch] across all [figmaSiblings] using direct unordered node scores and
     * per-sibling bounded subtree overlap, penalizing non-matching optional branches below `0` so
     * an empty alternative wins cleanly when no Figma sibling corresponds to the branch.
     *
     * @param branch Candidate [ChoiceBranch] under evaluation.
     * @param figmaSiblings Visible direct children of the Figma container.
     * @param perChildSignals Independently extracted [NodeSimilarityScorer.SubtreeSignals] per sibling.
     * @param hasEmptyAlternative True when [ChoiceNode] also permits rendering zero nodes.
     * @param hasCompetingContentBranch True when another branch in the same choice has texts, icons, or images.
     * @return Deterministic integer score for ranking [branch].
     */
    private fun scoreUnorderedOrOverlayBranch(
        branch: ChoiceBranch,
        figmaSiblings: List<LayoutNode>,
        perChildSignals: List<NodeSimilarityScorer.SubtreeSignals>,
        hasEmptyAlternative: Boolean,
        hasCompetingContentBranch: Boolean
    ): Int {
        if (branch.nodes.isEmpty()) return 0
        val semanticOverlap = branch.nodes.sumOf { branchNode ->
            perChildSignals.maxOfOrNull { figmaSignals ->
                scorer.scoreSemanticSubtreeOverlap(listOf(branchNode), figmaSignals)
            } ?: 0
        }
        val directBest = branch.nodes.sumOf { branchNode ->
            figmaSiblings.maxOfOrNull { figmaNode -> scorer.scoreForUnorderedMatch(figmaNode, branchNode) } ?: 0
        }
        // A container that pairs directly with a design sibling is related, e.g. an empty
        // `Box(Modifier.border(...))` read as the design's ring ellipse.
        if (hasEmptyAlternative && branch.nodes.all { it is ContainerNode } && semanticOverlap <= 0 && directBest <= 0) {
            return UNRELATED_OPTIONAL_CONTAINER_SCORE
        }
        val overlap = branch.nodes.sumOf { branchNode ->
            perChildSignals.maxOfOrNull { figmaSignals ->
                scorer.scoreSubtreeOverlap(listOf(branchNode), figmaSignals)
            } ?: 0
        }
        val total = directBest + overlap + loadingBranchPenalty(branch, figmaSiblings, hasCompetingContentBranch)
        return if (hasEmptyAlternative && total <= 0) EMPTY_SINGLE_NODE_BRANCH_SCORE else total
    }

    /**
     * Evaluates all candidate branches of [choice] using [scoreBranch] and selects the highest-scoring
     * branch, resolving ties deterministically via bounded subtree overlap against [figmaWindow].
     */
    private inline fun selectBestBranch(
        choice: ChoiceNode,
        figmaWindow: List<LayoutNode>,
        scoreBranch: (ChoiceBranch) -> Int
    ): ChoiceBranch = selectBestBranch(candidateBranches(choice), figmaWindow, scoreBranch)

    private inline fun selectBestBranch(
        candidates: List<ChoiceBranch>,
        figmaWindow: List<LayoutNode>,
        scoreBranch: (ChoiceBranch) -> Int
    ): ChoiceBranch {
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())
        val hasCompetingContentBranch = candidates.any { containsVisualContent(it.nodes) }

        var bestBranch = candidates.first()
        var bestScore = scoreBranch(bestBranch) + loadingBranchPenalty(bestBranch, figmaWindow, hasCompetingContentBranch)

        for (index in 1 until candidates.size) {
            val branch = candidates[index]
            val score = scoreBranch(branch) + loadingBranchPenalty(branch, figmaWindow, hasCompetingContentBranch)
            if (score > bestScore ||
                (score == bestScore && breaksTieBySubtreeOverlap(branch, bestBranch, figmaWindow))
            ) {
                bestScore = score
                bestBranch = branch
            }
        }
        return bestBranch
    }

    /**
     * Deprioritizes loading or contentless skeleton branches when the Figma target contains real
     * visual content (texts, icons, or images) and the branch has no semantic text overlap with it.
     */
    private fun loadingBranchPenalty(
        branch: ChoiceBranch,
        figmaWindow: List<LayoutNode>,
        hasCompetingContentBranch: Boolean
    ): Int {
        if (branch.nodes.isEmpty() || figmaWindow.isEmpty()) return 0
        if (!containsVisualContent(figmaWindow)) return 0
        val figmaSignals = scorer.collectSubtreeSignals(figmaWindow)
        if (figmaSignals.hasAnySignal && scorer.scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals) > 0) {
            return 0
        }
        if (branch.isLoading) return LOADING_BRANCH_PENALTY
        if (hasCompetingContentBranch && !containsVisualContent(branch.nodes)) return CONTENTLESS_SKELETON_PENALTY
        return 0
    }

    /**
     * Returns true when any node in [nodes] (within [remainingDepth] levels) is a text, icon, or image.
     */
    private fun containsVisualContent(nodes: List<LayoutNode>, remainingDepth: Int = MAX_CONTENT_SCAN_DEPTH): Boolean {
        if (remainingDepth <= 0) return false
        for (node in nodes) {
            val hasContent = when (node) {
                is TextNode -> true
                is LeafNode -> node.kind == LeafKind.ICON || node.kind == LeafKind.IMAGE || node.kind == LeafKind.CONTROL
                is ContainerNode -> containsVisualContent(node.children, remainingDepth - 1)
                is RepeatNode -> containsVisualContent(node.nodes, remainingDepth - 1)
                is ChoiceNode -> node.branches.any { containsVisualContent(it.nodes, remainingDepth - 1) }
            }
            if (hasContent) return true
        }
        return false
    }

    /**
     * Returns all declared branches with non-visual `Spacer` leaves stripped (so a spacer-only
     * fallback branch like `else Spacer(...)` acts as an empty visual alternative), plus an
     * implicit empty alternative when `choice.isOptional` is true and no empty branch exists.
     */
    private fun candidateBranches(choice: ChoiceNode): List<ChoiceBranch> {
        val visualBranches = choice.branches.map { branch ->
            val visual = filterVisualComposeNodes(branch.nodes)
            if (visual.size == branch.nodes.size) branch else branch.copy(nodes = visual)
        }
        if (!choice.isOptional || visualBranches.any { it.nodes.isEmpty() }) {
            return visualBranches
        }
        return visualBranches + ChoiceBranch(emptyList())
    }

    /**
     * Scores a branch against one design node. A branch with several nodes, e.g. an early
     * return guard, is compared with the design node's children.
     */
    private fun scoreSingleNodeBranch(figmaNode: LayoutNode, branch: ChoiceBranch): Int {
        if (branch.nodes.isEmpty()) return EMPTY_SINGLE_NODE_BRANCH_SCORE
        val baseScore = when {
            branch.nodes.size == 1 -> scorer.scoreNodePair(figmaNode, branch.nodes.single())
            // Multi-node branch (e.g. early return guard): compare against Figma container children if available
            figmaNode is ContainerNode -> scorer.scoreSequence(figmaNode.children, branch.nodes)
            else -> scorer.scoreNodePair(figmaNode, branch.nodes.first())
        }
        val figmaSignals = scorer.collectSubtreeSignals(listOf(figmaNode))
        val semanticOverlap = if (figmaSignals.hasAnySignal) {
            scorer.scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals)
        } else {
            0
        }
        return baseScore + semanticOverlap
    }

    /**
     * Scores a branch against the next design siblings. A branch of containers only wins over
     * an empty alternative when there is genuine semantic evidence against the front design node
     * (beyond generic container/type overlap), and not when the next required Compose sibling fits
     * the front design node strictly better.
     */
    private fun scoreContainerBranch(
        branch: ChoiceBranch,
        lookaheadSiblings: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hasEmptyAlternative: Boolean,
        hints: ComposeMatchHints
    ): Int {
        // Prevent an unrelated optional container branch (e.g. a closed modal, padded divider, or
        // selection-mode bar) from stealing remainingFigma[0] when it lacks match evidence, or when
        // it has no semantic overlap with remainingFigma[0] and the next required Compose sibling fits.
        if (hasEmptyAlternative && branch.nodes.isNotEmpty() && branch.nodes.all { it is ContainerNode }) {
            if (remainingFigma.isNotEmpty() &&
                branch.nodes.all { isPureDividerWrapper(it) } &&
                !isDividerNode(remainingFigma.first())
            ) {
                return UNRELATED_OPTIONAL_CONTAINER_SCORE
            }
            if (!hasContainerBranchSemanticEvidence(branch.nodes, remainingFigma, hints)) {
                return UNRELATED_OPTIONAL_CONTAINER_SCORE
            }
            val nextRequired = lookaheadSiblings.firstOrNull { !it.isOptional }
            if (nextRequired != null && remainingFigma.isNotEmpty()) {
                val frontSignals = scorer.collectSubtreeSignals(listOf(remainingFigma.first()))
                val branchHasSemanticOverlap = frontSignals.hasAnySignal &&
                    scorer.scoreSemanticSubtreeOverlap(branch.nodes, frontSignals) > 0
                val requiredHasSemanticOverlap = frontSignals.hasAnySignal &&
                    scorer.scoreSemanticSubtreeOverlap(listOf(nextRequired), frontSignals) > 0
                if (!branchHasSemanticOverlap && requiredHasSemanticOverlap) {
                    val branchScore = scorer.scoreNodePair(remainingFigma.first(), branch.nodes.first())
                    val requiredScore = scorer.scoreNodePair(remainingFigma.first(), nextRequired)
                    if (requiredScore >= branchScore) {
                        return UNRELATED_OPTIONAL_CONTAINER_SCORE
                    }
                }
            }
        }

        val spliced = branch.nodes.take(MAX_COMPARISON_WINDOW) + lookaheadSiblings
        val windowSize = maxOf(spliced.size, remainingFigma.size)
            .coerceAtMost(MAX_COMPARISON_WINDOW)
        val sequenceScore = scorer.scoreSequence(remainingFigma, spliced, maxWindow = windowSize)
        if (!hasEmptyAlternative && branch.nodes.isNotEmpty() && remainingFigma.isNotEmpty()) {
            val figmaSignals = scorer.collectSubtreeSignals(remainingFigma.take(MAX_COMPARISON_WINDOW))
            if (figmaSignals.hasAnySignal) {
                return sequenceScore +
                    scorer.scoreSemanticSubtreeOverlap(branch.nodes, figmaSignals) * COMPETING_BRANCH_SEMANTIC_MULTIPLIER
            }
        }
        return sequenceScore
    }

    /**
     * Checks whether any container in [branchNodes] shares name or known text signals with the
     * leading Figma nodes it would occupy, justifying its selection over an empty branch. The fixed
     * words of a template count too, e.g. `"$deals deals found"` against "4 deals found".
     */
    private fun hasContainerBranchSemanticEvidence(
        branchNodes: List<LayoutNode>,
        remainingFigma: List<LayoutNode>,
        hints: ComposeMatchHints
    ): Boolean {
        if (remainingFigma.isEmpty()) return false
        for (composeNode in branchNodes) {
            if (composeNode !is ContainerNode) return true
            val hasEvidence = remainingFigma.any { design ->
                design is ContainerNode && (scorer.hasContainerMatchEvidence(design, composeNode) ||
                    scorer.countTextEvidence(design, composeNode, hints) > 0)
            }
            if (hasEvidence) return true
        }
        val figmaSignals = scorer.collectSubtreeSignals(remainingFigma)
        return figmaSignals.hasAnySignal && scorer.scoreSubtreeOverlap(branchNodes, figmaSignals) > 0
    }

    /**
     * Breaks ties deterministically between two non-empty branches using bounded descendant overlap.
     * Strict '>' preserves declaration-order priority when overlap scores are equal (NFR-06).
     */
    private fun breaksTieBySubtreeOverlap(
        candidate: ChoiceBranch,
        incumbent: ChoiceBranch,
        figmaNodes: List<LayoutNode>
    ): Boolean {
        if (candidate.nodes.isEmpty() || incumbent.nodes.isEmpty() || figmaNodes.isEmpty()) {
            return false
        }
        val figmaSignals = scorer.collectSubtreeSignals(figmaNodes)
        if (!figmaSignals.hasAnySignal) return false
        val candidateOverlap = scorer.scoreSubtreeOverlap(candidate.nodes, figmaSignals)
        val incumbentOverlap = scorer.scoreSubtreeOverlap(incumbent.nodes, figmaSignals)
        return candidateOverlap > incumbentOverlap
    }

    companion object {
        internal const val LOOKAHEAD_SIBLING_WINDOW: Int = 3
        private const val MAX_COMPARISON_WINDOW: Int = 8
        private const val MAX_CONTENT_SCAN_DEPTH: Int = 8
        private const val EMPTY_SINGLE_NODE_BRANCH_SCORE: Int = -1
        private const val LOADING_BRANCH_PENALTY: Int = -500
        private const val CONTENTLESS_SKELETON_PENALTY: Int = -250
        private const val UNRELATED_OPTIONAL_CONTAINER_SCORE: Int = -1000
        private const val COMPETING_BRANCH_SEMANTIC_MULTIPLIER: Int = 2
    }
}
