package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.knownValue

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
    ): RepeatMatchResult = match(
        repeat = repeat,
        remainingFigma = if (remainingFigma is RandomAccess) remainingFigma else remainingFigma.toList(),
        requiredTrailingSlots = followingCompose.sumOf(::minimumRequiredSlots),
        nextRequiredSibling = followingCompose.firstOrNull { !it.isOptional },
        nextOptionalSibling = followingCompose.firstOrNull()?.takeIf { it.isOptional }
    )

    /**
     * Matches groups using the caller's incrementally maintained summary of the Compose suffix.
     *
     * @param repeat Compose template to match.
     * @param remainingFigma Unconsumed Figma siblings in a random-access list.
     * @param requiredTrailingSlots Minimum Figma slots reserved for subsequent Compose siblings.
     * @param nextRequiredSibling First required Compose sibling after the repeat, if any.
     * @param nextOptionalSibling Adjacent optional sibling that can own a wrapped section.
     * @return Matched iteration groups and the number of Figma nodes they consume.
     */
    internal fun match(
        repeat: RepeatNode,
        remainingFigma: List<LayoutNode>,
        requiredTrailingSlots: Long,
        nextRequiredSibling: LayoutNode?,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        nextOptionalSibling: LayoutNode? = null
    ): RepeatMatchResult {
        val template = repeat.nodes
        if (template.isEmpty() || remainingFigma.isEmpty()) {
            return RepeatMatchResult(matchedGroups = emptyList(), consumedFigmaCount = 0)
        }

        val maxIterations = resolveMaxIterations(repeat.count)
        if (maxIterations == 0) {
            return RepeatMatchResult(matchedGroups = emptyList(), consumedFigmaCount = 0)
        }

        val templateSize = template.size

        val matchedGroups = mutableListOf<List<LayoutNode>>()
        var cursor = 0

        while (matchedGroups.size < maxIterations) {
            val remainingCount = remainingFigma.size - cursor
            // Ensure enough Figma nodes remain for one full template iteration plus required trailing siblings
            if (remainingCount < templateSize + requiredTrailingSlots) break

            val candidateGroup = remainingFigma.subList(cursor, cursor + templateSize)
            if (!isCompatibleGroup(candidateGroup, template, matchHints)) break
            if (isMarginWrappedOptionalSection(candidateGroup.first(), template.first(), nextOptionalSibling, matchHints)) break

            // Stop when the next trailing sibling matches this position strictly better than the loop template
            if (nextRequiredSibling != null
                && matchesFollowingSiblingBetter(
                    candidateGroup.first(),
                    template.first(),
                    nextRequiredSibling,
                    matchHints
                )
            ) {
                break
            }

            val normalizedGroup = candidateGroup.mapIndexed { index, figmaNode ->
                val effectiveTemplate = foldSingleChildComposeContainer(template[index], figmaNode, matchHints)
                unwrapOrFoldFigmaWrapper(figmaNode, effectiveTemplate, matchHints)
            }
            matchedGroups.add(normalizedGroup)
            cursor += templateSize
        }

        return RepeatMatchResult(
            matchedGroups = matchedGroups,
            consumedFigmaCount = cursor
        )
    }

    /**
     * Leaves a wrapped section for the adjacent optional container when its header direction
     * matches the wrapped design and differs from the repeat template.
     */
    private fun isMarginWrappedOptionalSection(
        figma: LayoutNode,
        template: LayoutNode,
        following: LayoutNode?,
        hints: LayoutMatchHints
    ): Boolean {
        if (template !is ContainerNode || following !is ContainerNode) return false
        val wrapped = findFigmaMarginWrapper(figma, LayoutDirection.VERTICAL, hints)?.inner as? ContainerNode
            ?: return false
        val heading = filterVisualComposeNodes(following.children).firstOrNull() as? ContainerNode ?: return false
        val direction = wrapped.direction.knownValue() ?: return false
        val templateDirection = template.direction.knownValue() ?: return false
        return direction != templateDirection && direction == heading.direction.knownValue()
    }
    private fun resolveMaxIterations(count: IrValue<Int>): Int = when (count) {
        is IrValue.Known -> count.value.coerceAtLeast(0)
        is IrValue.Unknown, IrValue.Absent -> Int.MAX_VALUE
    }

    /**
     * Returns true when each design node in [figmaGroup] has a compatible structure and
     * navigation region to the template node at the same index.
     */
    private fun isCompatibleGroup(
        figmaGroup: List<LayoutNode>,
        template: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): Boolean {
        for ((i, templateNode) in template.withIndex()) {
            val region = NavigationRegion.fromLabel(figmaGroup[i].name)
            if (region != null && region != matchHints.compose.navigationRegion(templateNode)) return false
            val effectiveTemplate = foldSingleChildComposeContainer(templateNode, figmaGroup[i], matchHints)
            val effectiveFigma = unwrapOrFoldFigmaWrapper(figmaGroup[i], effectiveTemplate, matchHints)
            if (!scorer.isStructurallyCompatible(effectiveFigma, effectiveTemplate)) {
                return false
            }
        }
        return true
    }

    /**
     * Returns true when the design node scores higher against the next Compose sibling than
     * against the repeat template, so the repeat should stop before it.
     */
    private fun matchesFollowingSiblingBetter(
        figmaNode: LayoutNode,
        templateHead: LayoutNode,
        nextFollowing: LayoutNode,
        matchHints: LayoutMatchHints
    ): Boolean {
        val effectiveFollowing = foldSingleChildComposeContainer(nextFollowing, figmaNode, matchHints)
        val followingScore = scorer.scoreNodePair(
            unwrapOrFoldFigmaWrapper(figmaNode, effectiveFollowing, matchHints),
            effectiveFollowing
        )
        if (followingScore <= 0) return false
        val effectiveTemplate = foldSingleChildComposeContainer(templateHead, figmaNode, matchHints)
        val templateScore = scorer.scoreNodePair(
            unwrapOrFoldFigmaWrapper(figmaNode, effectiveTemplate, matchHints),
            effectiveTemplate
        )
        return followingScore > templateScore
    }

    companion object {
        /**
         * Counts the minimum sibling slots reserved for [node]. Counts above the maximum list
         * size are equivalent for matching and capped so a sum over siblings fits in a Long.
         */
        internal fun minimumRequiredSlots(node: LayoutNode): Long {
            if (node.isOptional) return 0
            return when (node) {
                is ChoiceNode -> node.branches.minOfOrNull { it.nodes.size }?.toLong() ?: 0L
                is RepeatNode -> {
                    val knownCount = node.count.knownValue()?.coerceAtLeast(0) ?: 0
                    (knownCount.toLong() * node.nodes.size).coerceAtMost(Int.MAX_VALUE.toLong() + 1)
                }
                else -> 1L
            }
        }
    }
}
