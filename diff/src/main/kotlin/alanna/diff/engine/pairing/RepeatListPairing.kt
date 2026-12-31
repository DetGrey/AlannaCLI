package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.folding.isNeutralInnerContainer
import alanna.diff.engine.pairing.RepeatListPairing.Companion.MIN_ITEMS_AFTER_OTHER_LAYERS
import alanna.diff.engine.scoring.minimumRepeatTemplateScore
import alanna.diff.engine.scoring.scoreRepeatTemplateGroup

/**
 * Finds the design counterpart of a Compose loop among siblings that are not paired in order. The items lie
 * either in a list frame of their own, e.g. "Items" with six product cards, or loose among the other layers.
 */
internal class RepeatListPairing(private val repeatMatcher: RepeatNodeMatcher) {

    /**
     * Matches [repeat] with design siblings in [freeFigma], for a list whose items lie loose among other layers.
     * Only groups that fit the loop's template well enough are kept.
     *
     * The items normally start at the first free layer. When that layer does not fit, e.g. a label before the
     * markers in `[label, marker, marker, marker]`, the first later layer that starts at least
     * [MIN_ITEMS_AFTER_OTHER_LAYERS] items is used. One item alone could fit by chance.
     *
     * @param repeat Compose loop.
     * @param freeFigma Design siblings without a partner, in order.
     * @param matchHints Design hints and Compose hints.
     * @return The groups found, the number of design siblings they use and the layers before them.
     */
    fun matchLooseItems(repeat: RepeatNode, freeFigma: List<LayoutNode>, matchHints: LayoutMatchHints): LooseItems {
        val leading = matchLeadingItems(repeat, freeFigma, matchHints)
        if (leading.matchedGroups.isNotEmpty()) return LooseItems(skippedCount = 0, match = leading)
        for (start in 1..freeFigma.size - MIN_ITEMS_AFTER_OTHER_LAYERS) {
            val match = matchLeadingItems(repeat, freeFigma.subList(start, freeFigma.size), matchHints)
            if (match.matchedGroups.size >= MIN_ITEMS_AFTER_OTHER_LAYERS) return LooseItems(skippedCount = start, match = match)
        }
        return LooseItems(skippedCount = 0, match = leading)
    }

    /** Matches [repeat] with the first layers in [freeFigma] and keeps the groups that fit well enough. */
    private fun matchLeadingItems(repeat: RepeatNode, freeFigma: List<LayoutNode>, matchHints: LayoutMatchHints): RepeatMatchResult =
        qualifyingGroups(repeat, matchWithoutFollowers(repeat, freeFigma, matchHints).matchedGroups)

    /** Matches [repeat] with [figma] when no Compose sibling after the loop needs a design sibling. */
    private fun matchWithoutFollowers(
        repeat: RepeatNode,
        figma: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): RepeatMatchResult = repeatMatcher.match(
        repeat = repeat,
        remainingFigma = figma,
        requiredTrailingSlots = 0L,
        requiredSiblings = emptyList(),
        matchHints = matchHints
    )

    /**
     * Scores [figmaContainer] as a container wrapping repeated iterations of [repeat], returning
     * `null` if fewer than 2 children or less than 50% of its children match above threshold.
     */
    fun scoreListFrame(
        repeat: RepeatNode,
        figmaContainer: ContainerNode,
        figmaIndex: Int,
        matchHints: LayoutMatchHints
    ): ListFrameCandidate? {
        val totalChildren = figmaContainer.children.size
        if (totalChildren < 2) return null

        val match = matchWithoutFollowers(repeat, figmaContainer.children, matchHints)
        if (match.matchedGroups.size < 2 || match.consumedFigmaCount * 2 < totalChildren) {
            return null
        }

        var totalGroupScore = 0
        for (group in match.matchedGroups) {
            val groupScore = scoreRepeatTemplateGroup(group, repeat.nodes)
            if (groupScore < minimumRepeatTemplateScore(repeat.nodes, group)) return null
            totalGroupScore += groupScore
        }

        val averageScoreScaled = (totalGroupScore * 100) / match.matchedGroups.size
        return ListFrameCandidate(
            figmaIndex = figmaIndex,
            averageScoreScaled = averageScoreScaled,
            matchedGroupCount = match.matchedGroups.size
        )
    }

    /**
     * Returns `true` when [layer] is a frame around several items of [repeat], e.g. a design row with two pictures
     * in a grid, and not one item. The frame draws nothing, all its children fit the loop, and it lays them out in
     * another direction than the content of one item.
     */
    fun isFrameOfItems(layer: LayoutNode, repeat: RepeatNode, matchHints: LayoutMatchHints): Boolean {
        val frame = layer as? ContainerNode ?: return false
        val firstNode = repeat.nodes.firstOrNull() ?: return false
        if (firstNode is ContainerNode && firstNode.direction == frame.direction) return false
        if (!isNeutralInnerContainer(frame, matchHints)) return false
        val match = matchWithoutFollowers(repeat, frame.children, matchHints)
        return match.matchedGroups.size >= 2 && match.consumedFigmaCount == frame.children.size
    }

    /**
     * Finds the unmatched multi-child Figma container whose children achieve the highest average
     * template similarity score for [repeat], requiring at least two and at least 50% matched
     * children.
     */
    fun findListFrame(
        repeat: RepeatNode,
        figma: List<LayoutNode>,
        matchedFigma: BooleanArray,
        matchHints: LayoutMatchHints
    ): Int? {
        var bestCandidate: ListFrameCandidate? = null
        for (figmaIndex in figma.indices) {
            if (matchedFigma[figmaIndex]) continue
            val figmaContainer = figma[figmaIndex] as? ContainerNode ?: continue
            val candidate = scoreListFrame(repeat, figmaContainer, figmaIndex, matchHints) ?: continue
            if (bestCandidate == null || isBetterListFrame(candidate, bestCandidate)) {
                bestCandidate = candidate
            }
        }
        return bestCandidate?.figmaIndex
    }

    /**
     * Retains only the leading prefix of [rawGroups] whose items satisfy [scoreRepeatTemplateGroup]
     * against [repeat]'s template, preventing flat-sibling fallback from swallowing unrelated sections.
     */
    private fun qualifyingGroups(
        repeat: RepeatNode,
        rawGroups: List<List<LayoutNode>>
    ): RepeatMatchResult {
        if (rawGroups.isEmpty()) return RepeatMatchResult(emptyList(), 0)
        val qualifying = mutableListOf<List<LayoutNode>>()
        var consumed = 0
        for (group in rawGroups) {
            val minScore = minimumRepeatTemplateScore(repeat.nodes, group)
            if (scoreRepeatTemplateGroup(group, repeat.nodes) < minScore) break
            qualifying.add(group)
            consumed += group.size
        }
        return RepeatMatchResult(qualifying, consumed)
    }

    /**
     * Orders wrapped repeat candidates by average score, then by matched groups, then by the
     * earlier design position.
     */
    private fun isBetterListFrame(
        candidate: ListFrameCandidate,
        incumbent: ListFrameCandidate
    ): Boolean {
        if (candidate.averageScoreScaled != incumbent.averageScoreScaled) {
            return candidate.averageScoreScaled > incumbent.averageScoreScaled
        }
        if (candidate.matchedGroupCount != incumbent.matchedGroupCount) {
            return candidate.matchedGroupCount > incumbent.matchedGroupCount
        }
        return candidate.figmaIndex < incumbent.figmaIndex
    }

    /**
     * A design wrapper that may hold a repeated list, with its average match score.
     */
    data class ListFrameCandidate(
        val figmaIndex: Int,
        val averageScoreScaled: Int,
        val matchedGroupCount: Int
    )

    /**
     * The items of a loop among other design layers.
     *
     * @property skippedCount Number of layers before the first item.
     * @property match The items and the number of layers they use.
     */
    data class LooseItems(
        val skippedCount: Int,
        val match: RepeatMatchResult
    )

    private companion object {
        /** How many items must follow each other before a loop may start after layers that do not fit it. */
        private const val MIN_ITEMS_AFTER_OTHER_LAYERS: Int = 2
    }
}
