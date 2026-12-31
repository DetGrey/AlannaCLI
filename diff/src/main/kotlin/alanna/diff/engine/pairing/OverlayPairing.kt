package alanna.diff.engine.pairing

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.diff.engine.folding.foldSingleChildFigmaContainer
import alanna.diff.engine.folding.unwrapUnstyledFigmaLeafWrapper
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.SiblingMatchEvidence
import alanna.diff.engine.scoring.compareSiblings
import alanna.diff.engine.scoring.hasContainerMatchEvidence
import alanna.diff.shared.IrValueComparison
import alanna.diff.shared.compareIrValue
import java.util.SortedMap
import java.util.TreeMap

/**
 * Pairs found between design overlays and Compose siblings.
 *
 * @property pairsByComposeIndex Each pair by the index of its Compose sibling, in Compose order.
 * @property matchedFigma Indices of the design overlays that have a partner.
 * @property leftoverSiblings Other children of a design overlay whose one child is the partner. They have no
 *   Compose counterpart and are reported as missing.
 */
internal class OverlayPairs(
    val pairsByComposeIndex: SortedMap<Int, ChildAlignmentStep.MatchedPair>,
    val matchedFigma: Set<Int>,
    val leftoverSiblings: List<LayoutNode>
)

/**
 * Pairs the absolutely placed children of an Auto Layout container, such as a bottom bar or a dialog, with the
 * Compose siblings that fit them best, regardless of their place in the drawing order.
 *
 * @property context Hints and parent information.
 */
internal class OverlayPairing(
    private val context: SiblingContext,
    private val scorer: NodeSimilarityScorer
) {
    private val matchHints = context.matchHints

    /**
     * Pairs each design overlay in [figma] with the free Compose sibling that fits it best.
     *
     * @param figma Children of the design container, overlays and flow children.
     * @param compose Compose siblings with their choices replaced.
     * @return The pairs found.
     */
    fun pair(figma: List<LayoutNode>, compose: List<LayoutNode>): OverlayPairs {
        val pairsByComposeIndex = TreeMap<Int, ChildAlignmentStep.MatchedPair>()
        val matchedFigma = HashSet<Int>()
        val leftoverSiblings = mutableListOf<LayoutNode>()
        for (candidate in collectOverlayCandidates(figma, compose)) {
            if (candidate.figmaIndex in matchedFigma || candidate.composeIndex in pairsByComposeIndex) continue
            matchedFigma.add(candidate.figmaIndex)
            val resolved = resolveOverlayPair(figma[candidate.figmaIndex], compose[candidate.composeIndex])
            pairsByComposeIndex[candidate.composeIndex] =
                ChildAlignmentStep.MatchedPair(resolved.targetFigma, resolved.targetCompose)
            leftoverSiblings.addAll(resolved.unmatchedSiblings)
        }
        return OverlayPairs(pairsByComposeIndex, matchedFigma, leftoverSiblings)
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
    ): List<PairCandidate> {
        val candidates = mutableListOf<PairCandidate>()
        for (composeIndex in compose.indices) {
            val composeNode = compose[composeIndex]
            // A Compose overlay cannot pair with a flow sibling, so no flow sibling competes for it.
            val bestNonOverlayScore = if (composeNode.isOverlay) 0 else figma.maxOfOrNull { other ->
                if (other.isOverlay) 0 else scoreOverlayCandidate(other, composeNode)
            } ?: 0
            if (isSoleContentPair(figma, compose, composeNode)) continue
            for (figmaIndex in figma.indices) {
                val figmaOverlay = figma[figmaIndex]
                if (!figmaOverlay.isOverlay) continue
                val score = scoreOverlayCandidate(figmaOverlay, composeNode)
                // Do not let an overlay steal a Compose sibling that matches a non-overlay Figma sibling strictly better.
                if (score > 0 && score >= bestNonOverlayScore) {
                    candidates.add(PairCandidate(figmaIndex, composeIndex, score))
                }
            }
        }
        return candidates.sortedWith(PairCandidate.BEST_FIRST)
    }

    /**
     * Returns `true` when [composeNode] is the only container in the normal flow and the design has exactly one child
     * in the flow. The two hold the content together, so a layer placed on top of the content cannot take
     * [composeNode], e.g. a tooltip that contains the same words as the content.
     */
    private fun isSoleContentPair(figma: List<LayoutNode>, compose: List<LayoutNode>, composeNode: LayoutNode): Boolean =
        composeNode is ContainerNode && !composeNode.isOverlay &&
            compose.count { !it.isOverlay } == 1 && figma.count { !it.isOverlay } == 1

    /**
     * Scores a candidate Figma node (overlay or flow baseline) against [composeNode], unwrapping
     * unstyled single-child overlay leaf wrappers and folding structural Compose/Figma containers first.
     *
     * @param figmaNode Candidate Figma node.
     * @param composeNode Target Compose sibling node.
     * @return Positive similarity score for matching, or `0` when incompatible.
     */
    private fun scoreOverlayCandidate(
        figmaNode: LayoutNode,
        composeNode: LayoutNode
    ): Int {
        val effectiveCompose = context.foldCompose(composeNode, figmaNode)
        val effectiveFigma = resolveOverlayEffectiveFigma(figmaNode, effectiveCompose)
        val unorderedScore = scorer.scoreForUnorderedMatch(effectiveFigma, effectiveCompose)
        if (unorderedScore > 0) return unorderedScore
        if (effectiveFigma is ContainerNode && effectiveCompose is ContainerNode) {
            val evidence = compareSiblings(effectiveFigma, effectiveCompose, matchHints.compose)
            if (evidence != SiblingMatchEvidence.INCOMPATIBLE_TYPES &&
                evidence != SiblingMatchEvidence.SEMANTIC_CONFLICT &&
                hasContainerMatchEvidence(effectiveFigma, effectiveCompose)
            ) {
                return scorer.scoreNodePair(effectiveFigma, effectiveCompose)
            }
        }
        return 0
    }

    /**
     * Unwraps undecorated leaf/text wrappers (permitting an `isOverlay` outer shell) or folds
     * single-child structural containers before overlay scoring.
     *
     * @param figmaNode Candidate Figma node.
     * @param composeNode Target Compose sibling node.
     * @return Effective Figma node for similarity scoring.
     */
    private fun resolveOverlayEffectiveFigma(
        figmaNode: LayoutNode,
        composeNode: LayoutNode
    ): LayoutNode {
        val unwrapped = if (composeNode.isOverlay) unwrapOverlayScrim(figmaNode) else figmaNode
        return when (composeNode) {
            is TextNode, is LeafNode -> unwrapUnstyledFigmaLeafWrapper(
                figma = unwrapped,
                compose = composeNode,
                matchHints = matchHints,
                allowOuterOverlay = unwrapped.isOverlay
            )
            is ContainerNode -> foldSingleChildFigmaContainer(unwrapped, composeNode, matchHints)
            else -> unwrapped
        }
    }

    /**
     * Descends through a direction-mismatched `isOverlay` Figma wrapper (such as a vertical
     * wrapper containing an inner horizontal `AppBar` or bottom bar `Row`) when a direct child
     * container matches [composeNode]'s direction, carries positive semantic evidence, and strictly
     * outscores the outer wrapper, or unwraps an undecorated overlay leaf wrapper around a
     * matching text/leaf sibling. Any other direct siblings inside the wrapper are returned so they
     * are still reported honestly as unmatched Figma nodes.
     *
     * @param figmaOverlay Matched Figma `isOverlay` node.
     * @param composeNode Matched Compose sibling node.
     * @return [ResolvedOverlayPair] naming the final Figma target and any unwrapped leftover siblings.
     */
    private fun resolveOverlayPair(
        figmaOverlay: LayoutNode,
        composeNode: LayoutNode
    ): ResolvedOverlayPair {
        val targetOverlay = if (composeNode.isOverlay) unwrapOverlayScrim(figmaOverlay) else figmaOverlay
        val effectiveCompose = context.foldCompose(composeNode, targetOverlay)
        if (effectiveCompose is TextNode || effectiveCompose is LeafNode) {
            val unwrapped = unwrapUnstyledFigmaLeafWrapper(
                figma = targetOverlay,
                compose = effectiveCompose,
                matchHints = matchHints,
                allowOuterOverlay = true
            )
            return ResolvedOverlayPair(unwrapped, effectiveCompose, emptyList())
        }
        if (targetOverlay !is ContainerNode || effectiveCompose !is ContainerNode) {
            return ResolvedOverlayPair(targetOverlay, effectiveCompose, emptyList())
        }
        val outerDir = compareIrValue(targetOverlay.direction, effectiveCompose.direction)
        if (outerDir !is IrValueComparison.BothKnown || outerDir.figma == outerDir.compose) {
            val folded = foldSingleChildFigmaContainer(targetOverlay, effectiveCompose, matchHints)
            return ResolvedOverlayPair(folded, effectiveCompose, emptyList())
        }

        val bestChildIndex = findBetterChild(targetOverlay, effectiveCompose)
        if (bestChildIndex == null) {
            val folded = foldSingleChildFigmaContainer(targetOverlay, effectiveCompose, matchHints)
            return ResolvedOverlayPair(folded, effectiveCompose, emptyList())
        }
        val matchedChild = targetOverlay.children[bestChildIndex]
        // Figma can store padding on a single-child overlay wrapper (e.g. Fixed Bottom Bar 1:187 -> 1:188).
        // Merge it into the child.
        val target = if (targetOverlay.children.size == 1 && matchedChild is ContainerNode) {
            matchedChild.copy(padding = targetOverlay.padding.mergeWith(matchedChild.padding, "Overlay wrapper padding is unknown"))
        } else {
            matchedChild
        }
        val unmatched = targetOverlay.children.filterIndexed { index, _ -> index != bestChildIndex }
        return ResolvedOverlayPair(targetFigma = target, targetCompose = effectiveCompose, unmatchedSiblings = unmatched)
    }

    /**
     * Finds the child container of [overlay] that has the direction of [compose], shares a name or text with it
     * and scores higher than the overlay itself.
     *
     * @return The child's index, or `null` when the overlay itself is the best match.
     */
    private fun findBetterChild(overlay: ContainerNode, compose: ContainerNode): Int? {
        var bestIndex: Int? = null
        var bestScore = scorer.scoreNodePair(overlay, compose)
        for ((index, node) in overlay.children.withIndex()) {
            val child = node as? ContainerNode ?: continue
            val direction = compareIrValue(child.direction, compose.direction)
            if (direction !is IrValueComparison.BothKnown || direction.figma != direction.compose) continue
            if (!hasContainerMatchEvidence(child, compose)) continue
            val score = scorer.scoreNodePair(child, compose)
            if (score > bestScore) {
                bestScore = score
                bestIndex = index
            }
        }
        return bestIndex
    }

    /**
     * Unwraps a translucent scrim overlay container (such as a semi-transparent modal backdrop
     * wrapping a single dialog, sheet, or drawer card) to its inner [ContainerNode] child.
     */
    private fun unwrapOverlayScrim(node: LayoutNode): LayoutNode {
        val container = node as? ContainerNode ?: return node
        if (!container.isOverlay || container.children.size != 1) return node
        val child = container.children.single() as? ContainerNode ?: return node
        val fill = container.style.background.knownValue() as? BackgroundStyle.Solid ?: return node
        if (!isTranslucentSolid(fill)) return node
        if (container.style.border.knownValue() != null) return node
        val radius = container.style.cornerRadius.knownValue()
        if (radius != null && !radius.isZero) return node
        return child.copy(isOverlay = true)
    }

    /** Returns `true` when [fill] has an opacity strictly between 0 and 1. */
    private fun isTranslucentSolid(fill: BackgroundStyle.Solid): Boolean {
        val overrideAlpha = fill.alphaOverride.knownValue()
        if (overrideAlpha != null && overrideAlpha > 0f && overrideAlpha < 1f) return true
        val hex = fill.color.hexValue.knownValue()?.removePrefix("#") ?: return false
        if (hex.length != ARGB_HEX_LENGTH) return false
        val alphaByte = hex.substring(0, 2).toIntOrNull(16) ?: return false
        return alphaByte in 1 until OPAQUE_ALPHA_BYTE
    }

    /**
     * The chosen overlay pair and the siblings left unmatched.
     */
    private data class ResolvedOverlayPair(
        val targetFigma: LayoutNode,
        val targetCompose: LayoutNode,
        val unmatchedSiblings: List<LayoutNode>
    )

    private companion object {
        private const val ARGB_HEX_LENGTH: Int = 8
        private const val OPAQUE_ALPHA_BYTE: Int = 0xFF
    }
}
