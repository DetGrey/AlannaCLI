package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.findFigmaMarginWrapper
import alanna.diff.engine.folding.prepareCandidatePair
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.engine.scoring.countTextEvidence
import alanna.diff.engine.scoring.isStructurallyCompatible
import alanna.diff.shared.ChildCountRange
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isDividerNode
import alanna.diff.shared.isPureDividerWrapper

/**
 * Result of matching a Compose [RepeatNode] template against consecutive Figma sibling nodes.
 *
 * @property matchedGroups Ordered list of matched Figma node groups; each inner list represents one matched
 *                         iteration and has the same length as [RepeatNode.nodes]. It is one shorter without the
 *                         divider at the end, and longer when a loop at the end took several layers.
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
        requiredTrailingSlots = ChildCountRange.of(followingCompose).min,
        requiredSiblings = followingCompose.filterNot { it.isOptional },
        nextOptionalSibling = followingCompose.firstOrNull()?.takeIf { it.isOptional }
    )

    /**
     * Matches groups using the caller's incrementally maintained summary of the Compose suffix.
     *
     * @param repeat Compose template to match.
     * @param remainingFigma Unconsumed Figma siblings in a random-access list.
     * @param requiredTrailingSlots Minimum Figma slots reserved for subsequent Compose siblings.
     * @param requiredSiblings Compose siblings after the repeat that are always shown, in order.
     * @param nextOptionalSibling Adjacent optional sibling that can own a wrapped section.
     * @return Matched iteration groups and the number of Figma nodes they consume.
     */
    internal fun match(
        repeat: RepeatNode,
        remainingFigma: List<LayoutNode>,
        requiredTrailingSlots: Long,
        requiredSiblings: List<LayoutNode>,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        nextOptionalSibling: LayoutNode? = null
    ): RepeatMatchResult {
        val template = repeat.nodes
        if (template.isEmpty()) return RepeatMatchResult(matchedGroups = emptyList(), consumedFigmaCount = 0)
        val followers = LoopFollowers(requiredTrailingSlots, requiredSiblings, nextOptionalSibling)
        val shortTemplate = withoutEndDivider(template)
        val maxIterations = resolveMaxIterations(repeat.count)
        val isCrowdedOut = remainingFigma.size < shortTemplate.size + followers.requiredSlots

        val matchedGroups = mutableListOf<List<LayoutNode>>()
        var cursor = 0
        while (matchedGroups.size < maxIterations && cursor < remainingFigma.size) {
            val available = remainingFigma.subList(cursor, remainingFigma.size)
            // The last item often lacks the divider that the other items end with.
            val item = listOf(template, shortTemplate).firstOrNull { nodes ->
                (isCrowdedOut || available.size >= nodes.size + followers.requiredSlots) &&
                    startsWithItem(available, nodes, matchHints)
            } ?: break
            if (isCrowdedOut && !fitsLoopBetterThanFollowers(available.first(), item.first(), followers, matchHints)) break
            if (belongsToFollower(available, item, shortTemplate, followers, matchHints)) break

            val innerLoopStart = item.lastIndex
            val layerCount = innerLoopStart + countInnerLoopLayers(available, item, followers, matchHints)
            matchedGroups.add(
                List(layerCount) { index ->
                    prepareCandidatePair(available[index], item[minOf(index, innerLoopStart)], matchHints).figma
                }
            )
            cursor += layerCount
        }
        return RepeatMatchResult(matchedGroups = matchedGroups, consumedFigmaCount = cursor)
    }

    /**
     * Counts the design layers that belong to the last node of one loop item. This is one layer, unless the item
     * ends with a loop of its own, e.g. `groups.forEach { Header(it); it.rows.forEach { Row(...) } }`. The inner loop
     * then takes every row up to the next header.
     *
     * @param available Design layers the outer loop can still take.
     * @param item Template nodes of one outer loop item.
     * @param followers Siblings declared after the outer loop.
     * @param hints Hints used to compare design and Compose nodes.
     */
    private fun countInnerLoopLayers(
        available: List<LayoutNode>,
        item: List<LayoutNode>,
        followers: LoopFollowers,
        hints: LayoutMatchHints
    ): Int {
        val innerLoop = item.last() as? RepeatNode
        if (innerLoop == null || item.size < 2) return 1
        val layers = available.subList(item.lastIndex, available.size)
        return match(innerLoop, layers, followers.requiredSlots, listOf(item.first()) + followers.required, hints).consumedFigmaCount.coerceAtLeast(1)
    }

    /**
     * The Compose siblings declared after a loop, which may own the design layer the loop would take next.
     *
     * @property requiredSlots Fewest design layers these siblings need.
     * @property required Siblings that are always shown, in order.
     * @property nextOptional Sibling right after the loop when it is optional.
     */
    private class LoopFollowers(
        val requiredSlots: Long,
        val required: List<LayoutNode>,
        val nextOptional: LayoutNode?
    ) {
        /** First sibling that is always shown, if any. */
        val nextRequired: LayoutNode? = required.firstOrNull()
    }

    /**
     * Returns `true` when [layer] fits the loop better than every sibling that is always shown after it.
     *
     * This decides who gets a layer when those siblings would reserve all the design layers that are left, e.g.
     * `items.forEach { Row(it) }; Button(); Footer()` against a design with two rows and nothing below them. The
     * design then lacks some of the siblings, and the rows belong to the loop. With an equal score the sibling
     * keeps its layer.
     *
     * @param layer Design layer the loop would take next.
     * @param templateHead First node of the loop template.
     * @param followers Siblings declared after the loop.
     * @param hints Hints used to compare design and Compose nodes.
     */
    private fun fitsLoopBetterThanFollowers(
        layer: LayoutNode,
        templateHead: LayoutNode,
        followers: LoopFollowers,
        hints: LayoutMatchHints
    ): Boolean {
        val loopScore = scoreCandidate(layer, templateHead, hints)
        return loopScore > 0 && followers.required.all { scoreCandidate(layer, it, hints) < loopScore }
    }

    /** Scores [layer] against [candidate] after both are folded for comparison. */
    private fun scoreCandidate(layer: LayoutNode, candidate: LayoutNode, hints: LayoutMatchHints): Int {
        val pair = prepareCandidatePair(layer, candidate, hints)
        return scorer.scoreNodePair(pair.figma, pair.compose)
    }

    /**
     * Returns [template] without a divider at its end, e.g. `Item(); HorizontalDivider()` for a design that draws no
     * lines, or `Item(); if (!isLast) HorizontalDivider()` for the last item.
     */
    private fun withoutEndDivider(template: List<LayoutNode>): List<LayoutNode> {
        val last = template.last()
        return if (template.size >= 2 && isDividerNode(last)) template.dropLast(1) else template
    }

    /**
     * Returns `true` when the loop should stop, because the next design layer fits a sibling after the loop better.
     *
     * @param available Design layers the loop can still take.
     * @param item Template nodes the next layers would be paired with.
     * @param shortTemplate Shortest form of one loop item, see [withoutEndDivider].
     * @param followers Siblings declared after the loop.
     * @param hints Hints used to compare design and Compose nodes.
     */
    private fun belongsToFollower(
        available: List<LayoutNode>,
        item: List<LayoutNode>,
        shortTemplate: List<LayoutNode>,
        followers: LoopFollowers,
        hints: LayoutMatchHints
    ): Boolean {
        val layer = available.first()
        if (isMarginWrappedOptionalSection(layer, item.first(), followers.nextOptional, hints)) return true
        if (followers.nextRequired != null) {
            return matchesFollowingSiblingBetter(layer, item.first(), followers.nextRequired, hints)
        }
        // An optional section right after the loop, e.g. `if (staples.isNotEmpty()) item { Staples() }`,
        // reserves no design slot. It can still own the last design node the loop could take.
        return followers.nextOptional != null &&
            !startsWithItem(available.drop(item.size), shortTemplate, hints) &&
            fitsOptionalSiblingBetter(layer, item.first(), followers.nextOptional, hints)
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
        val wrapped = findFigmaMarginWrapper(figma, LayoutAxis.VERTICAL, hints)?.inner as? ContainerNode
            ?: return false
        val heading = filterVisualComposeNodes(following.children).firstOrNull() as? ContainerNode ?: return false
        val direction = wrapped.direction.knownValue() ?: return false
        val templateDirection = template.direction.knownValue() ?: return false
        return direction != templateDirection && direction == heading.direction.knownValue()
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
        val (siblingFigma, sibling) = prepareCandidatePair(figmaNode, optionalSibling, matchHints)
        val siblingScore = scorer.scoreNodePair(siblingFigma, sibling)
        if (siblingScore <= 0) return false
        val (templateFigma, template) = prepareCandidatePair(figmaNode, templateHead, matchHints)
        val templateScore = scorer.scoreNodePair(templateFigma, template)
        if (siblingScore != templateScore) return siblingScore > templateScore
        if (siblingFigma !is ContainerNode || sibling !is ContainerNode) return false
        if (templateFigma !is ContainerNode || template !is ContainerNode) return false
        return countTextEvidence(siblingFigma, sibling, matchHints.compose) >
            countTextEvidence(templateFigma, template, matchHints.compose)
    }

    private fun resolveMaxIterations(count: IrValue<Int>): Int = when (count) {
        is IrValue.Known -> count.value.coerceAtLeast(0)
        is IrValue.Unknown, IrValue.Absent -> Int.MAX_VALUE
    }

    /**
     * Returns `true` when [layers] can start with one loop item: there are enough of them, and each has a
     * compatible structure and navigation region to the template node at the same index.
     */
    private fun startsWithItem(
        layers: List<LayoutNode>,
        template: List<LayoutNode>,
        matchHints: LayoutMatchHints
    ): Boolean = layers.size >= template.size &&
        template.withIndex().all { (index, node) -> fitsTemplateNode(layers[index], node, matchHints) }

    /** Returns `true` when [layer] and [templateNode] have a compatible structure and navigation region. */
    private fun fitsTemplateNode(layer: LayoutNode, templateNode: LayoutNode, matchHints: LayoutMatchHints): Boolean {
        val region = NavigationRegion.fromLabel(layer.name)
        if (region != null && region != matchHints.compose.navigationRegion(templateNode)) return false
        val (effectiveFigma, effectiveTemplate) = prepareCandidatePair(layer, templateNode, matchHints)
        if (!isDividerNode(effectiveTemplate)) {
            return !isPureDividerWrapper(effectiveFigma) && isStructurallyCompatible(effectiveFigma, effectiveTemplate)
        }
        if (isDividerNode(effectiveFigma)) return true
        // A divider also fits a frame around one plain shape, which may be a drawn line.
        val isOtherContainer = effectiveFigma is ContainerNode &&
            (effectiveFigma.children.singleOrNull() as? LeafNode)?.kind != LeafKind.GENERIC
        return !isOtherContainer && isStructurallyCompatible(effectiveFigma, effectiveTemplate)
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
        val followingScore = scoreCandidate(figmaNode, nextFollowing, matchHints)
        return followingScore > 0 && followingScore > scoreCandidate(figmaNode, templateHead, matchHints)
    }
}
