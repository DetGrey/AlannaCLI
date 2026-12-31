package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.matchesInAnyTheme
import alanna.diff.engine.scoring.NodeSimilarityScorer.MAX_SCORING_DEPTH
import alanna.diff.shared.IrValueComparison
import alanna.diff.shared.compareIrValue
import kotlin.math.abs
import kotlin.math.min

/**
 * Stateless, deterministic structural and semantic similarity scorer between Figma and Compose
 * [LayoutNode] subtrees (NFR-06, NFR-07).
 *
 * Used by the branch selection, the loop matching, and child alignment strategies to pick
 * the best structural match in bounded time without mutating IR nodes.
 */
object NodeSimilarityScorer {

    internal const val MAX_SCORING_DEPTH: Int = 2
    internal const val MAX_SAMPLED_CHILDREN: Int = 4

    internal const val SCORE_SAME_TYPE: Int = 10
    private const val SCORE_SAME_DIRECTION: Int = 5
    private const val SCORE_DIRECTION_MISMATCH_PENALTY: Int = -2
    internal const val SCORE_EXACT_TEXT: Int = 10
    private const val SCORE_CASE_INSENSITIVE_TEXT: Int = 8
    private const val SCORE_SAME_LEAF_KIND: Int = 6
    internal const val SCORE_SAME_NAME: Int = 4
    private const val SCORE_CANVAS_GRAPHIC_MATCH: Int = 12
    private const val SCORE_SAME_FONT_SIZE: Int = 4
    private const val SCORE_SAME_TINT: Int = 2
    private const val FONT_SIZE_TOLERANCE_SP: Float = 0.5f
    private const val LEAF_CONTAINER_NAME_BONUS: Int = 8
    private const val UNMATCHED_NODE_PENALTY: Int = -2

    /** Minimum unordered score required to pair two containers without forced fallback. */
    internal const val MIN_UNORDERED_CONTAINER_SCORE: Int = 18

    /** Minimum unordered score required to pair two leaves or text nodes. */
    internal const val MIN_UNORDERED_LEAF_OR_TEXT_SCORE: Int = 14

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
    ): Int = when (val compose = asShapeLeafFor(figma, compose)) {
        is ContainerNode -> if (figma is ContainerNode) scoreContainers(figma, compose, depth) else 0
        is TextNode -> if (figma is TextNode) scoreTexts(figma, compose) else 0
        is LeafNode -> when {
            figma is LeafNode -> scoreLeaves(figma, compose)
            isLeafAgainstContainer(figma, compose) -> scoreLeafAgainstContainer(figma as ContainerNode, compose)
            else -> 0
        }
        is ChoiceNode -> scoreChoiceAgainstSingle(figma, compose, depth)
        is RepeatNode -> {
            val head = compose.nodes.firstOrNull()
            if (depth > 0 && head != null) scoreNodePair(figma, head, depth - 1) else 0
        }
    }

    /**
     * Scores a concrete node pair for unordered (z-order) alignment. Returns `0` when the pair
     * lacks sufficient evidence to prevent blind pairings (e.g. a scroll column vs. a background leaf).
     * Allows a leaf the code draws itself, such as `Canvas`, to pair with a pure graphic Figma container containing
     * no text nodes.
     */
    internal fun scoreForUnorderedMatch(figma: LayoutNode, compose: LayoutNode): Int {
        val compose = asShapeLeafFor(figma, compose)
        if (figma is ContainerNode &&
            compose is LeafNode &&
            compose.isFreeDrawing &&
            isPureGraphicContainer(figma)
        ) {
            return SCORE_CANVAS_GRAPHIC_MATCH
        }

        val evidence = compareSiblings(figma, compose)
        if (evidence == SiblingMatchEvidence.INCOMPATIBLE_TYPES) return 0
        if (evidence == SiblingMatchEvidence.SEMANTIC_CONFLICT &&
            !(figma is ContainerNode && compose is ContainerNode && hasContainerMatchEvidence(figma, compose))
        ) {
            return 0
        }

        val score = scoreNodePair(figma, compose)
        return when (compose) {
            is ContainerNode if figma is ContainerNode -> {
                if (!hasContainerMatchEvidence(figma, compose) || score < MIN_UNORDERED_CONTAINER_SCORE) 0 else score
            }
            is TextNode if figma is TextNode -> {
                // A text read from data, e.g. `Text(item.title)`, has no wording to compare. The same
                // font size is then the evidence that it is the design text at this place.
                val sized = if (evidence == SiblingMatchEvidence.TYPE_ONLY && !hasKnownText(compose) &&
                    hasSameFontSize(figma, compose)
                ) score + SCORE_SAME_FONT_SIZE else score
                if (evidence.hasSemanticMatch || sized >= MIN_UNORDERED_LEAF_OR_TEXT_SCORE) sized else 0
            }
            is LeafNode if figma is LeafNode -> {
                when {
                    evidence.hasSemanticMatch || score >= MIN_UNORDERED_LEAF_OR_TEXT_SCORE -> score
                    compose.isFreeDrawing -> SCORE_CANVAS_GRAPHIC_MATCH
                    else -> 0
                }
            }
            else -> 0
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
        // A RepeatNode can consume multiple Figma siblings, so leftover Figma nodes are not penalized
        // as unmatched when a repeat is present in the Compose window.
        val hasRepeatInCompose = (0 until composeWindow).any { composeNodes[it] is RepeatNode }
        if (!hasRepeatInCompose) {
            total += (figmaWindow - pairedCount) * UNMATCHED_NODE_PENALTY
        }
        return total
    }

    /**
     * Scores two containers by direction and children. Direction is skipped when either side
     * is unknown, e.g. a design frame without Auto Layout.
     */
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

        if (hasMatchingLabel(figma.name, compose.name) || isFloatingActionButtonPair(figma, compose)) {
            score += SCORE_SAME_NAME
        }

        if (depth >= MAX_SCORING_DEPTH) {
            val sharedTexts = min(countSharedKnownTexts(figma, compose), MAX_SAMPLED_CHILDREN)
            score += sharedTexts * SCORE_EXACT_TEXT
        }

        if (depth > 0 && figma.children.isNotEmpty() && compose.children.isNotEmpty()) {
            score += scoreContainerChildren(figma, compose, depth)
        }
        if (compose.direction.knownValue() == LayoutDirection.STACK) {
            val soleBody = compose.children.singleOrNull() as? ContainerNode
            if (soleBody != null && soleBody.style.isUnset && soleBody.direction.knownValue() != LayoutDirection.STACK) {
                return maxOf(score, scoreContainers(figma, soleBody, depth))
            }
        }
        return score
    }

    /**
     * Samples child similarity between [figma] and [compose]. For lazy lists and grids, children
     * are templates rather than 1:1 positional slots, so each sampled design child takes its best
     * matching Compose child instead of rewarding lazy lists that declare extra optional sections.
     */
    private fun scoreContainerChildren(
        figma: ContainerNode,
        compose: ContainerNode,
        depth: Int
    ): Int {
        if (compose.isLazyContainer) {
            val sampledFigma = figma.children.take(MAX_SAMPLED_CHILDREN)
            return sampledFigma.sumOf { figmaChild ->
                (compose.children.maxOfOrNull { composeChild ->
                    scoreNodePair(figmaChild, composeChild, depth - 1)
                } ?: 0) / 2
            }
        }
        val sampleCount = min(min(figma.children.size, compose.children.size), MAX_SAMPLED_CHILDREN)
        var total = 0
        for (i in 0 until sampleCount) {
            // Divide nested score to keep direct node matches dominant over deep descendants
            total += scoreNodePair(figma.children[i], compose.children[i], depth - 1) / 2
        }
        return total
    }

    /** Returns `true` when both texts have a known font size and the sizes are equal. */
    private fun hasSameFontSize(figma: TextNode, compose: TextNode): Boolean {
        val designSize = figma.fontSizeSp.knownValue() ?: return false
        val composeSize = compose.fontSizeSp.knownValue() ?: return false
        return abs(designSize - composeSize) < FONT_SIZE_TOLERANCE_SP
    }

    /**
     * Scores two texts by their content, with less for a case-insensitive match, and by name.
     */
    internal fun scoreTexts(figma: TextNode, compose: TextNode): Int {
        var score = SCORE_SAME_TYPE
        val figmaText = figma.text.foldWhitespace()
        val composeText = compose.text.foldWhitespace()
        if (figmaText.isNotEmpty() && composeText.isNotEmpty()) {
            if (figmaText == composeText) {
                score += SCORE_EXACT_TEXT
            } else if (figmaText.equals(composeText, ignoreCase = true)) {
                score += SCORE_CASE_INSENSITIVE_TEXT
            }
        }
        if (hasMatchingLabel(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        return score
    }

    /**
     * Scores two leaves by kind, name and tint. The same known tint separates icons that only
     * differ by colour, e.g. `when (state) { Correct -> Icon(tint = Blue); Incorrect -> Icon(tint = Red) }`
     * against a red design icon.
     */
    internal fun scoreLeaves(figma: LeafNode, compose: LeafNode): Int {
        var score = SCORE_SAME_TYPE
        if (figma.kind == compose.kind) {
            score += SCORE_SAME_LEAF_KIND
        }
        if (hasMatchingLabel(figma.name, compose.name)) {
            score += SCORE_SAME_NAME
        }
        // Compare by hex, so a theme token and a literal with the same colour count as the same tint.
        val figmaTint = figma.tint.knownValue()
        if (figmaTint != null && compose.tint.knownValue()?.matchesInAnyTheme(figmaTint) == true) {
            score += SCORE_SAME_TINT
        }
        return score
    }

    /**
     * Scores a design node against the first node of each branch and returns the best score.
     */
    internal fun scoreChoiceAgainstSingle(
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

    private fun scoreLeafAgainstContainer(figma: ContainerNode, compose: LeafNode): Int {
        val nameBonus = if (compareNames(figma.name, compose.name) == SiblingMatchEvidence.NAME_MATCH) LEAF_CONTAINER_NAME_BONUS else 0
        return MIN_UNORDERED_LEAF_OR_TEXT_SCORE + nameBonus
    }

}
