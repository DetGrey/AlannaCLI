package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode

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
 * Decouples [IRConformanceDiffVisitor] from child-matching heuristics so the upcoming
 * 1-element lookahead tree matcher can plug in cleanly without changing traversal code.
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
 * Baseline linear child alignment strategy supporting [ChoiceNode] branch splicing,
 * [RepeatNode] group matching, and `isOptional` node skipping in deterministic order (A.21 Rule 5).
 */
class SequentialChildAlignmentStrategy(
    private val choiceSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    private val repeatMatcher: RepeatNodeMatcher = RepeatNodeMatcher(),
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) : ChildAlignmentStrategy {

    /**
     * Aligns [figmaChildren] and [composeChildren] sequentially while expanding [ChoiceNode] branches,
     * matching [RepeatNode] templates, and skipping absent optional Compose nodes.
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep> {
        val steps = mutableListOf<ChildAlignmentStep>()
        val composeQueue = ArrayDeque(composeChildren)
        var figmaIndex = 0
        var choiceExpansions = 0

        while (composeQueue.isNotEmpty()) {
            val composeNode = composeQueue.removeFirst()
            val remainingFigma = if (figmaIndex < figmaChildren.size) {
                figmaChildren.subList(figmaIndex, figmaChildren.size)
            } else {
                emptyList()
            }

            when (composeNode) {
                is ChoiceNode -> {
                    // Stop expanding if a container contains too many nested ChoiceNodes
                    if (choiceExpansions >= MAX_CHOICE_EXPANSIONS) continue
                    choiceExpansions++
                    val selectedBranch = choiceSelector.selectInContainer(
                        choice = composeNode,
                        followingCompose = composeQueue.toList(),
                        remainingFigma = remainingFigma
                    )
                    // Splice winning branch nodes (0, 1, or N) at the front of the Compose queue in source order
                    for (i in selectedBranch.nodes.lastIndex downTo 0) {
                        composeQueue.addFirst(selectedBranch.nodes[i])
                    }
                }

                is RepeatNode -> {
                    val match = repeatMatcher.match(
                        repeat = composeNode,
                        remainingFigma = remainingFigma,
                        followingCompose = composeQueue.toList()
                    )
                    steps.add(ChildAlignmentStep.MatchedRepeat(composeNode, match.matchedGroups))
                    figmaIndex += match.consumedFigmaCount
                }

                else -> {
                    if (figmaIndex >= figmaChildren.size) {
                        val step = if (composeNode.isOptional) {
                            ChildAlignmentStep.SkippedOptionalCompose(composeNode)
                        } else {
                            ChildAlignmentStep.UnmatchedCompose(composeNode)
                        }
                        steps.add(step)
                        continue
                    }

                    val figmaNode = figmaChildren[figmaIndex]
                    if (composeNode.isOptional && shouldSkipOptionalCompose(figmaNode, composeNode, composeQueue)) {
                        steps.add(ChildAlignmentStep.SkippedOptionalCompose(composeNode))
                        continue
                    }

                    steps.add(ChildAlignmentStep.MatchedPair(figma = figmaNode, compose = composeNode))
                    figmaIndex++
                }
            }
        }

        // Emit any trailing Figma children that were not matched by Compose
        while (figmaIndex < figmaChildren.size) {
            steps.add(ChildAlignmentStep.UnmatchedFigma(figmaChildren[figmaIndex]))
            figmaIndex++
        }

        return steps
    }

    /**
     * Determines whether an optional Compose node should be skipped at [figmaNode], either because
     * the types are structurally incompatible or because the next required Compose sibling matches
     * [figmaNode] strictly better.
     */
    private fun shouldSkipOptionalCompose(
        figmaNode: LayoutNode,
        optionalCompose: LayoutNode,
        remainingCompose: ArrayDeque<LayoutNode>
    ): Boolean {
        if (!scorer.isStructurallyCompatible(figmaNode, optionalCompose)) return true

        val nextRequired = remainingCompose.firstOrNull { !it.isOptional } ?: return false
        val optionalScore = scorer.scoreNodePair(figmaNode, optionalCompose)
        val nextRequiredScore = scorer.scoreNodePair(figmaNode, nextRequired)
        return nextRequiredScore > optionalScore
    }

    companion object {
        private const val MAX_CHOICE_EXPANSIONS: Int = 64
    }
}
