package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode

/**
 * Result of matching a Compose [RepeatNode] template against consecutive Figma sibling nodes.
 *
 * @property matchedGroups Ordered list of matched Figma node groups; each inner list has the same
 *                         length as [RepeatNode.nodes] and represents one matched iteration.
 * @property consumedFigmaCount Total number of Figma sibling nodes consumed across all matched groups.
 */
data class RepeatMatchResult(
    val matchedGroups: List<List<LayoutNode>>,
    val consumedFigmaCount: Int
)

/**
 * Matches a Compose [RepeatNode] (from `for`, `forEach`, `repeat`, or `LazyColumn`/`LazyRow` items)
 * against consecutive structurally compatible Figma children (NFR-06, NFR-07).
 *
 * Stops deterministically before swallowing trailing required Compose siblings (such as a footer
 * button or card placed after a loop) and respects known iteration bounds (`RepeatNode.count`).
 */
class RepeatNodeMatcher(
    private val scorer: NodeSimilarityScorer = NodeSimilarityScorer
) {

    /**
     * Matches [repeat] against leading groups in [remainingFigma], reserving space for
     * [followingCompose] siblings so trailing elements are not greedily consumed by the loop.
     *
     * @param repeat The [RepeatNode] containing the single-iteration template and optional count.
     * @param remainingFigma Unconsumed Figma sibling nodes starting at the current index.
     * @param followingCompose Compose sibling nodes declared after [repeat] in the same container.
     * @return [RepeatMatchResult] containing all matched iteration groups and the consumed node count.
     */
    fun match(
        repeat: RepeatNode,
        remainingFigma: List<LayoutNode>,
        followingCompose: List<LayoutNode>
    ): RepeatMatchResult {
        val template = repeat.nodes
        if (template.isEmpty() || remainingFigma.isEmpty()) {
            return RepeatMatchResult(matchedGroups = emptyList(), consumedFigmaCount = 0)
        }

        val maxIterations = resolveMaxIterations(repeat.count)
        if (maxIterations == 0) {
            return RepeatMatchResult(matchedGroups = emptyList(), consumedFigmaCount = 0)
        }

        val requiredTrailingSlots = countRequiredTrailingSlots(followingCompose)
        val nextFollowing = followingCompose.firstOrNull { !it.isOptional }
        val templateSize = template.size

        val matchedGroups = mutableListOf<List<LayoutNode>>()
        var cursor = 0

        while (matchedGroups.size < maxIterations) {
            val remainingCount = remainingFigma.size - cursor
            // Ensure enough Figma nodes remain for one full template iteration plus required trailing siblings
            if (remainingCount < templateSize + requiredTrailingSlots) break

            val candidateGroup = remainingFigma.subList(cursor, cursor + templateSize)
            if (!isCompatibleGroup(candidateGroup, template)) break

            // Stop when the next trailing sibling matches this position strictly better than the loop template
            if (nextFollowing != null
                && matchesFollowingSiblingBetter(
                    candidateGroup.first(),
                    template.first(), nextFollowing
                )
            ) {
                break
            }

            matchedGroups.add(candidateGroup)
            cursor += templateSize
        }

        return RepeatMatchResult(
            matchedGroups = matchedGroups,
            consumedFigmaCount = cursor
        )
    }

    private fun resolveMaxIterations(count: IrValue<Int>): Int = when (count) {
        is IrValue.Known -> count.value.coerceAtLeast(0)
        is IrValue.Unknown, IrValue.Absent -> Int.MAX_VALUE
    }

    /**
     * Counts the minimum number of concrete Figma sibling slots required by [followingCompose].
     * Optional nodes, choices with empty branches, and dynamic repeats require 0 guaranteed slots.
     */
    private fun countRequiredTrailingSlots(followingCompose: List<LayoutNode>): Int {
        var required = 0
        for (node in followingCompose) {
            if (node.isOptional) continue
            required += when (node) {
                is ChoiceNode -> node.branches.minOfOrNull { it.nodes.size } ?: 0
                is RepeatNode -> {
                    val knownCount = (node.count as? IrValue.Known)?.value?.coerceAtLeast(0) ?: 0
                    knownCount * node.nodes.size
                }
                else -> 1
            }
        }
        return required
    }

    private fun isCompatibleGroup(
        figmaGroup: List<LayoutNode>,
        template: List<LayoutNode>
    ): Boolean {
        for (i in template.indices) {
            if (!scorer.isStructurallyCompatible(figmaGroup[i], template[i])) {
                return false
            }
        }
        return true
    }

    private fun matchesFollowingSiblingBetter(
        figmaNode: LayoutNode,
        templateHead: LayoutNode,
        nextFollowing: LayoutNode
    ): Boolean {
        val followingScore = scorer.scoreNodePair(figmaNode, nextFollowing)
        if (followingScore <= 0) return false
        val templateScore = scorer.scoreNodePair(figmaNode, templateHead)
        return followingScore > templateScore
    }
}
