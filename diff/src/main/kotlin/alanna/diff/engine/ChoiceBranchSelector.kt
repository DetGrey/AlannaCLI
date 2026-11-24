package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode

/**
 * Deterministically selects the best-matching [ChoiceBranch] from a [ChoiceNode] against
 * the concrete Figma IR tree (A.21 Rule 5, NFR-06, NFR-07).
 *
 * Supports branches containing 0 (empty alternative), 1, or multiple ordered [LayoutNode]s,
 * as well as optional choices (`ChoiceNode.isOptional == true`). Ties are always broken
 * deterministically in favor of the earliest branch in declaration order.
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
    ): ChoiceBranch {
        val candidates = candidateBranches(choice)
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())

        var bestBranch = candidates.first()
        var bestScore = scoreSingleNodeBranch(figmaNode, bestBranch)

        for (index in 1 until candidates.size) {
            val branch = candidates[index]
            val score = scoreSingleNodeBranch(figmaNode, branch)
            // Strict '>' guarantees first-declared branch wins ties deterministically (NFR-06)
            if (score > bestScore) {
                bestScore = score
                bestBranch = branch
            }
        }
        return bestBranch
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
     * @return The winning [ChoiceBranch] whose nodes will be spliced into the container traversal.
     */
    fun selectInContainer(
        choice: ChoiceNode,
        followingCompose: List<LayoutNode>,
        remainingFigma: List<LayoutNode>
    ): ChoiceBranch {
        val candidates = candidateBranches(choice)
        if (candidates.isEmpty()) return ChoiceBranch(emptyList())

        val lookaheadSiblings = followingCompose.take(LOOKAHEAD_SIBLING_WINDOW)
        var bestBranch = candidates.first()
        var bestScore = scoreContainerBranch(bestBranch, lookaheadSiblings, remainingFigma)

        for (index in 1 until candidates.size) {
            val branch = candidates[index]
            val score = scoreContainerBranch(branch, lookaheadSiblings, remainingFigma)
            // Strict '>' guarantees first-declared branch wins ties deterministically (NFR-06)
            if (score > bestScore) {
                bestScore = score
                bestBranch = branch
            }
        }
        return bestBranch
    }

    /**
     * Returns all declared branches plus an implicit empty alternative when `choice.isOptional` is true
     * and no empty branch is already declared (e.g. a `when` expression without an `else` clause).
     */
    private fun candidateBranches(choice: ChoiceNode): List<ChoiceBranch> {
        if (!choice.isOptional || choice.branches.any { it.nodes.isEmpty() }) {
            return choice.branches
        }
        return choice.branches + ChoiceBranch(emptyList())
    }

    private fun scoreSingleNodeBranch(figmaNode: LayoutNode, branch: ChoiceBranch): Int {
        if (branch.nodes.isEmpty()) return EMPTY_SINGLE_NODE_BRANCH_SCORE
        if (branch.nodes.size == 1) {
            return scorer.scoreNodePair(figmaNode, branch.nodes.single())
        }
        // Multi-node branch (e.g. early return guard): compare against Figma container children if available
        if (figmaNode is ContainerNode) {
            return scorer.scoreSequence(figmaNode.children, branch.nodes)
        }
        return scorer.scoreNodePair(figmaNode, branch.nodes.first())
    }

    private fun scoreContainerBranch(
        branch: ChoiceBranch,
        lookaheadSiblings: List<LayoutNode>,
        remainingFigma: List<LayoutNode>
    ): Int {
        val spliced = branch.nodes.take(MAX_COMPARISON_WINDOW) + lookaheadSiblings
        val windowSize = maxOf(spliced.size, remainingFigma.size)
            .coerceAtMost(MAX_COMPARISON_WINDOW)
        return scorer.scoreSequence(remainingFigma, spliced, maxWindow = windowSize)
    }

    companion object {
        internal const val LOOKAHEAD_SIBLING_WINDOW: Int = 3
        private const val MAX_COMPARISON_WINDOW: Int = 8
        private const val EMPTY_SINGLE_NODE_BRANCH_SCORE: Int = -1
    }
}
