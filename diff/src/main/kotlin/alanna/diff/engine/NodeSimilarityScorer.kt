package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.diff.engine.NodeSimilarityScorer.MAX_SCORING_DEPTH
import kotlin.math.min

/**
 * Stateless, deterministic structural and semantic similarity scorer between Figma and Compose
 * [LayoutNode] subtrees (NFR-06, NFR-07).
 *
 * Used by [ChoiceBranchSelector], [RepeatNodeMatcher], and child alignment strategies to pick
 * the best structural match in bounded time without mutating IR nodes.
 */
object NodeSimilarityScorer {

    private const val MAX_SCORING_DEPTH: Int = 2
    private const val MAX_SAMPLED_CHILDREN: Int = 4

    private const val SCORE_SAME_TYPE: Int = 10
    private const val SCORE_SAME_DIRECTION: Int = 5
    private const val SCORE_DIRECTION_MISMATCH_PENALTY: Int = -2
    private const val SCORE_EXACT_TEXT: Int = 10
    private const val SCORE_CASE_INSENSITIVE_TEXT: Int = 8
    private const val SCORE_SAME_LEAF_KIND: Int = 6
    private const val SCORE_SAME_NAME: Int = 4
    private const val UNMATCHED_NODE_PENALTY: Int = -2

    /**
     * Returns true when [figma] and [compose] represent structurally compatible node categories
     * (e.g. Container↔Container, Text↔Text, Leaf↔Leaf, or a matching Choice/Repeat representative).
     *
     * @param figma Concrete Figma IR node.
     * @param compose Compose IR node to test for structural compatibility.
     * @return `true` when the nodes share a compatible structural kind.
     */
    fun isStructurallyCompatible(figma: LayoutNode, compose: LayoutNode): Boolean = when (compose) {
        is ContainerNode -> figma is ContainerNode
        is TextNode -> figma is TextNode
        is LeafNode -> figma is LeafNode && isCompatibleLeafKind(figma.kind, compose.kind)
        is ChoiceNode -> compose.branches.any { branch ->
            val head = branch.nodes.firstOrNull()
            head != null && isStructurallyCompatible(figma, head)
        }
        is RepeatNode -> {
            val head = compose.nodes.firstOrNull()
            head != null && isStructurallyCompatible(figma, head)
        }
    }

    /**
     * Computes a deterministic similarity score between [figma] and [compose] up to bounded depth.
     * Higher scores indicate stronger structural and semantic resemblance.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Compose IR node.
     * @param depth Remaining recursive depth budget (defaults to [MAX_SCORING_DEPTH]).
     * @return Deterministic integer similarity score.
     */
    fun scoreNodePair(
        figma: LayoutNode,
        compose: LayoutNode,
        depth: Int = MAX_SCORING_DEPTH
    ): Int = when (compose) {
        is ContainerNode -> if (figma is ContainerNode) scoreContainers(figma, compose, depth) else 0
        is TextNode -> if (figma is TextNode) scoreTexts(figma, compose) else 0
        is LeafNode -> if (figma is LeafNode) scoreLeaves(figma, compose) else 0
        is ChoiceNode -> scoreChoiceAgainstSingle(figma, compose, depth)
        is RepeatNode -> {
            val head = compose.nodes.firstOrNull()
            if (depth > 0 && head != null) scoreNodePair(figma, head, depth - 1) else 0
        }
    }

    /**
     * Scores two ordered sibling sequences pairwise up to [maxWindow] elements, applying a small
     * penalty for unmatched required nodes so empty choice branches win when trailing siblings align.
     *
     * @param figmaNodes Remaining Figma sibling nodes.
     * @param composeNodes Candidate Compose sibling nodes (e.g. spliced choice branch + following siblings).
     * @param maxWindow Maximum number of leading positions to compare.
     * @return Deterministic aggregate similarity score for the sequence alignment.
     */
    fun scoreSequence(
        figmaNodes: List<LayoutNode>,
        composeNodes: List<LayoutNode>,
        maxWindow: Int = 6
    ): Int {
        val figmaWindow = min(figmaNodes.size, maxWindow)
        val composeWindow = min(composeNodes.size, maxWindow)
        val pairedCount = min(figmaWindow, composeWindow)

        var total = 0
        for (i in 0 until pairedCount) {
            total += scoreNodePair(figmaNodes[i], composeNodes[i])
        }

        // Penalize surplus unmatched non-optional Compose nodes or leftover Figma nodes within the window
        for (i in pairedCount until composeWindow) {
            if (!composeNodes[i].isOptional) {
                total += UNMATCHED_NODE_PENALTY
            }
        }
        total += (figmaWindow - pairedCount) * UNMATCHED_NODE_PENALTY
        return total
    }

    private fun scoreContainers(
        figma: ContainerNode,
        compose: ContainerNode,
        depth: Int
    ): Int {
        var score = SCORE_SAME_TYPE

        // Skip direction bonus/penalty when either side is Unknown (e.g. Figma frame lacking Auto Layout)
        when (val dir = compareIrValue(figma.direction, compose.direction)) {
            is IrValueComparison.BothKnown -> {
                score += if (dir.figma == dir.compose) SCORE_SAME_DIRECTION else SCORE_DIRECTION_MISMATCH_PENALTY
            }
            is IrValueComparison.Skipped,
            IrValueComparison.BothAbsent,
            is IrValueComparison.PresenceMismatch -> Unit
        }

        if (hasMatchingName(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }

        if (depth > 0 && figma.children.isNotEmpty() && compose.children.isNotEmpty()) {
            val sampleCount = min(min(figma.children.size, compose.children.size), MAX_SAMPLED_CHILDREN)
            for (i in 0 until sampleCount) {
                // Divide nested score to keep direct node matches dominant over deep descendants
                score += scoreNodePair(figma.children[i], compose.children[i], depth - 1) / 2
            }
        }
        return score
    }

    private fun scoreTexts(figma: TextNode, compose: TextNode): Int {
        var score = SCORE_SAME_TYPE
        val figmaText = figma.text.trim()
        val composeText = compose.text.trim()
        if (figmaText.isNotEmpty() && composeText.isNotEmpty()) {
            if (figmaText == composeText) {
                score += SCORE_EXACT_TEXT
            } else if (figmaText.equals(composeText, ignoreCase = true)) {
                score += SCORE_CASE_INSENSITIVE_TEXT
            }
        }
        if (hasMatchingName(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        return score
    }

    private fun scoreLeaves(figma: LeafNode, compose: LeafNode): Int {
        var score = SCORE_SAME_TYPE
        if (figma.kind == compose.kind) {
            score += SCORE_SAME_LEAF_KIND
        }
        if (hasMatchingName(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        return score
    }

    private fun scoreChoiceAgainstSingle(
        figma: LayoutNode,
        choice: ChoiceNode,
        depth: Int
    ): Int {
        if (depth <= 0) return 0
        var best = 0
        for (branch in choice.branches) {
            val head = branch.nodes.firstOrNull() ?: continue
            val candidateScore = scoreNodePair(figma, head, depth - 1)
            if (candidateScore > best) {
                best = candidateScore
            }
        }
        return best
    }

    private fun isCompatibleLeafKind(figmaKind: LeafKind, composeKind: LeafKind): Boolean =
        figmaKind == composeKind || figmaKind == LeafKind.GENERIC || composeKind == LeafKind.GENERIC

    private fun hasMatchingName(figmaName: String?, composeName: String?): Boolean {
        if (figmaName.isNullOrBlank() || composeName.isNullOrBlank()) return false
        return figmaName.trim().equals(composeName.trim(), ignoreCase = true)
    }
}
