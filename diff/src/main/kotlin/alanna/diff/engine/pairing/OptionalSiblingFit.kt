package alanna.diff.engine.pairing

import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.diff.engine.folding.CandidatePair
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.countTextEvidence
import alanna.diff.shared.singleChildChain

/**
 * Returns `true` when [candidate] fits [layer] better than [current] does. Used when the code may show either of them,
 * and the design does not say which one it draws.
 *
 * The highest similarity score decides. With an equal score, [candidate] is the better fit when:
 * - it has a background like the layer and [current] has none, e.g. `if (done.isNotEmpty()) item { Card { ... } }`
 *   after a loop of plain columns, or
 * - its texts explain more of the layer's labels. For example, a design `Pantry staples` section scores the same
 *   against a category and a pantry section, but only the pantry section's `"Pantry staples not added ($count)"`
 *   explains its label.
 *
 * @param layer Design layer both nodes could be paired with.
 * @param candidate Compose node that may take the layer from [current].
 * @param current Compose node that takes the layer otherwise.
 * @param scorer Scores a pair of nodes.
 * @param hints Hints used to compare texts.
 * @param fold Folds the wrappers of a design layer and a Compose node before they are compared.
 */
internal fun fitsLayerBetter(
    layer: LayoutNode,
    candidate: LayoutNode,
    current: LayoutNode,
    scorer: NodeSimilarityScorer,
    hints: ComposeMatchHints,
    fold: (LayoutNode, LayoutNode) -> CandidatePair
): Boolean {
    val candidatePair = fold(layer, candidate)
    val candidateScore = scorer.scoreNodePair(candidatePair.figma, candidatePair.compose)
    if (candidateScore <= 0) return false
    val currentPair = fold(layer, current)
    val currentScore = scorer.scoreNodePair(currentPair.figma, currentPair.compose)
    if (candidateScore != currentScore) return candidateScore > currentScore
    val onlyCandidateIsPainted = paintsBackground(candidatePair.compose) && !paintsBackground(currentPair.compose)
    if (paintsBackground(candidatePair.figma) && onlyCandidateIsPainted) return true
    val candidateLabels = countLabels(candidatePair, hints) ?: return false
    val currentLabels = countLabels(currentPair, hints) ?: return false
    return candidateLabels > currentLabels
}

/** Returns `true` when [node], or the only node inside it, is a container with a background. */
private fun paintsBackground(node: LayoutNode): Boolean =
    singleChildChain(node).any { it is ContainerNode && it.style.background != IrValue.Absent }

/** Counts the design labels that the texts in the code explain, or returns `null` when one side is no container. */
private fun countLabels(pair: CandidatePair, hints: ComposeMatchHints): Int? {
    val design = pair.figma as? ContainerNode ?: return null
    val compose = pair.compose as? ContainerNode ?: return null
    return countTextEvidence(design, compose, hints)
}
