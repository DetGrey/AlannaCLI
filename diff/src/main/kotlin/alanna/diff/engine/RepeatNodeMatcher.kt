package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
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

        val baseTemplate = if (template.size >= 2 && template.last().isOptional && isDividerNode(template.last())) {
            template.dropLast(1)
        } else {
            null
        }

        val matchedGroups = mutableListOf<List<LayoutNode>>()
        var cursor = 0

        while (matchedGroups.size < maxIterations) {
            val remainingCount = remainingFigma.size - cursor
            // Ensure enough Figma nodes remain for one template iteration (with or without an optional
            // trailing divider) plus required trailing siblings.
            val activeTemplate = when {
                remainingCount >= template.size + requiredTrailingSlots &&
                    isCompatibleGroup(remainingFigma.subList(cursor, cursor + template.size), template, matchHints) ->
                    template
                baseTemplate != null &&
                    remainingCount >= baseTemplate.size + requiredTrailingSlots &&
                    isCompatibleGroup(remainingFigma.subList(cursor, cursor + baseTemplate.size), baseTemplate, matchHints) ->
                    baseTemplate
                else -> break
            }
            val activeSize = activeTemplate.size
            val candidateGroup = remainingFigma.subList(cursor, cursor + activeSize)
            if (isMarginWrappedOptionalSection(candidateGroup.first(), activeTemplate.first(), nextOptionalSibling, matchHints)) break

            // Stop when the next trailing sibling matches this position strictly better than the loop template
            if (nextRequiredSibling != null
                && matchesFollowingSiblingBetter(
                    candidateGroup.first(),
                    activeTemplate.first(),
                    nextRequiredSibling,
                    matchHints
                )
            ) {
                break
            }
            // An optional section right after the loop, e.g. `if (staples.isNotEmpty()) item { Staples() }`,
            // reserves no design slot. It can still own the last design node the loop could take.
            if (nextRequiredSibling == null && nextOptionalSibling != null &&
                isLastCompatibleGroup(remainingFigma, cursor + activeSize, baseTemplate ?: template, matchHints) &&
                fitsOptionalSiblingBetter(candidateGroup.first(), activeTemplate.first(), nextOptionalSibling, matchHints)
            ) {
                break
            }

            val normalizedGroup = candidateGroup.mapIndexed { index, figmaNode ->
                val effectiveTemplate = foldSingleChildComposeContainer(activeTemplate[index], figmaNode, matchHints)
                unwrapOrFoldFigmaWrapper(figmaNode, effectiveTemplate, matchHints)
            }
            matchedGroups.add(normalizedGroup)
            cursor += activeSize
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
    /**
     * Returns `true` when the group the loop is about to take is the last one it can take, because
     * the design nodes after it cannot form another loop item: too few are left, or they do not fit
     * [template].
     *
     * Example: a loop of category sections against the design `[Fruits, Meat, Pantry staples]`.
     * When the loop is about to take `Pantry staples`, no design node is left after it, so this
     * returns `true`.
     *
     * @param remainingFigma Design nodes the loop can still take.
     * @param nextStart Index in [remainingFigma] right after the group the loop is about to take.
     * @param template Compose nodes of one loop item.
     * @param matchHints Hints used to compare design and Compose nodes.
     * @return `true` when no further loop item can start at [nextStart].
     */
    private fun isLastCompatibleGroup(
        remainingFigma: List<LayoutNode>,
        nextStart: Int,
        template: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): Boolean {
        if (nextStart + template.size > remainingFigma.size) return true
        return !isCompatibleGroup(remainingFigma.subList(nextStart, nextStart + template.size), template, matchHints)
    }

    /**
     * Returns `true` when the optional sibling after the loop fits [figmaNode] better than the loop
     * template does: a higher score, or an equal score with more design labels explained by its
     * texts. For example, a design `Pantry staples` section scores the same against a category
     * template and a pantry section, but only the pantry section's `"Pantry staples not added ($count)"`
     * explains its label.
     *
     * @param figmaNode Design node the loop would take next.
     * @param templateHead First node of the loop template.
     * @param optionalSibling Optional Compose sibling declared right after the loop.
     * @param matchHints Hints used to fold wrappers and read template beginnings.
     * @return `true` when [optionalSibling] should own [figmaNode].
     */
    private fun fitsOptionalSiblingBetter(
        figmaNode: LayoutNode,
        templateHead: LayoutNode,
        optionalSibling: LayoutNode,
        matchHints: LayoutMatchHints
    ): Boolean {
        val sibling = foldSingleChildComposeContainer(optionalSibling, figmaNode, matchHints)
        val siblingFigma = unwrapOrFoldFigmaWrapper(figmaNode, sibling, matchHints)
        val siblingScore = scorer.scoreNodePair(siblingFigma, sibling)
        if (siblingScore <= 0) return false
        val template = foldSingleChildComposeContainer(templateHead, figmaNode, matchHints)
        val templateFigma = unwrapOrFoldFigmaWrapper(figmaNode, template, matchHints)
        val templateScore = scorer.scoreNodePair(templateFigma, template)
        if (siblingScore != templateScore) return siblingScore > templateScore
        if (siblingFigma !is ContainerNode || sibling !is ContainerNode) return false
        if (templateFigma !is ContainerNode || template !is ContainerNode) return false
        return scorer.countTextEvidence(siblingFigma, sibling, matchHints.compose) >
            scorer.countTextEvidence(templateFigma, template, matchHints.compose)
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
            if (isDividerNode(effectiveTemplate) && isDividerNode(effectiveFigma)) {
                continue
            }
            if (isPureDividerWrapper(effectiveFigma) && !isDividerNode(effectiveTemplate)) {
                return false
            }
            if (isDividerNode(effectiveTemplate) &&
                effectiveFigma is ContainerNode &&
                !isPureDividerWrapper(effectiveFigma) &&
                (effectiveFigma.children.singleOrNull() as? LeafNode)?.kind != LeafKind.GENERIC
            ) {
                return false
            }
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
