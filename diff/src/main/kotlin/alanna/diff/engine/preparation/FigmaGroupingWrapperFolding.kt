package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.findFigmaMarginWrapper
import alanna.diff.engine.folding.fixedGaps
import alanna.diff.engine.folding.isConfirmedUndecorated
import alanna.diff.engine.folding.isNeutralInnerContainer
import alanna.diff.engine.folding.isUnstyledStaticContainer
import alanna.diff.engine.folding.prepareCandidatePair
import alanna.diff.engine.folding.spacingFromGaps
import alanna.diff.engine.folding.unwrapUnstyledFigmaLeafWrapper
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.engine.pairing.isUnpaired
import alanna.diff.engine.scoring.compareSiblings
import alanna.diff.engine.scoring.isStructurallyCompatible
import alanna.diff.shared.ChildCountRange
import alanna.diff.shared.MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.singleChildChain
import alanna.diff.shared.soleContentOf

/** A comparison-only Figma container, with the specific missing label if folding exposed one. */
internal data class FigmaGroupingFold(val container: ContainerNode, val missingLabel: TextNode? = null)

/**
 * Normalizes Figma grouping wrappers of [figma] against the Compose container [compose] during diffing,
 * leaving `--dump-ir=figma` untouched. Three patterns are folded:
 * 1. **Margin wrappers:** an undecorated single-child frame whose only padding sits on the main axis
 *    (CSS `margin-top` exported as a frame). The margin is added to the gap between siblings, so it is
 *    compared with the Compose `spacing` instead of being matched as a separate layer.
 * 2. **Same-direction groups:** an undecorated, unpadded child container with the parent's direction
 *    (for example two sub-rows inside a `Row`) is flattened into the parent when Compose declares a
 *    loop (`RepeatNode`) or enough flat children to align the groups, including a single missing child.
 *    A group that is one item of the loop is kept, see [isOneLoopItem]. So are all groups when the code draws
 *    exactly as many children as the design has, see [hasExactlyAsManyChildren].
 * 3. **Groups with padding before or after them:** a group as in 2 that also has padding on the main axis is
 *    flattened when a condition in Compose shows its children, see [openPaddedGroups].
 *
 * Margin wrappers are kept when a Compose child already carries a known one-sided main-axis inset, since
 * the margin may then be expressed as child padding rather than as spacing.
 *
 * @param figma Figma container prepared for alignment.
 * @param compose Compose container (after Compose folding) it will be aligned with.
 * @param matchHints Design hints confirming undecorated Figma frames.
 * @return The container with folded children and gap-aware spacing, or its original form.
 */
internal fun foldFigmaGroupingWrappers(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): FigmaGroupingFold {
    val original = FigmaGroupingFold(figma)
    val axis = LayoutAxis.of(figma.direction.knownValue()) ?: return original
    if (!axis.isPrimaryIn(compose.direction) || figma.children.isEmpty()) return original
    // Scaffold sections are projected by ScaffoldContentAlignment, which needs the original wrappers.
    if (compose.role == ContainerRole.SCAFFOLD) return original
    val composeChildren = filterVisualComposeNodes(compose.children)
    val loops = composeChildren.filterIsInstance<RepeatNode>()
    val hasRepeat = loops.isNotEmpty()
    val keepsGroups = hasRepeat && hasExactlyAsManyChildren(figma, composeChildren)
    val flattenAllowed = !keepsGroups &&
        (hasRepeat || (composeChildren.size >= 2 && composeChildren.size >= figma.children.size))
    val marginsAllowed = !composeChildrenHaveMainAxisPadding(composeChildren, axis)

    fun run(flatten: Boolean): FlatResult? =
        GroupingFolder(axis, matchHints, marginsAllowed, { flatten }, loops).process(figma, allowEdgeMargins = false)

    val candidate = if (flattenAllowed) run(true) else null
    // A flattened result only counts when it has no margin before the first or after the last piece.
    val hasNoEdgeMargins = candidate != null &&
        candidate.pieces.first().lead == 0f && candidate.pieces.last().trail == 0f
    val flattened = when {
        candidate == null || !hasNoEdgeMargins -> null
        hasRepeat -> candidate
        candidate.pieces.size == composeChildren.size + 1 ->
            exposeSingleMissingText(candidate, composeChildren, figma, matchHints)
                ?: candidate.takeIf { fitsFlattenedWithOuterExtras(it, composeChildren, figma, matchHints) }
        candidate.pieces.size > composeChildren.size &&
            candidate.pieces.size > figma.children.size &&
            fitsFlattenedWithOuterExtras(candidate, composeChildren, figma, matchHints) -> candidate
        composeChildren.size > figma.children.size &&
            fitsChildSequence(candidate, composeChildren, figma, matchHints) -> candidate
        else -> null
    }
    val result = openPaddedGroups(figma, composeChildren, axis, marginsAllowed, matchHints) ?: flattened
        ?: openGroupsWrittenAsSiblings(figma, composeChildren, axis, marginsAllowed, matchHints) ?: run(false)
    if (result == null || !result.changed) {
        return foldPaddedFirstGroupWithOuterExtras(figma, composeChildren, matchHints) ?: original
    }

    val gaps = result.gaps
    val spacing = if (gaps.isEmpty()) figma.spacing else IrValue.Known(spacingFromGaps(gaps))
    return FigmaGroupingFold(figma.copy(children = result.pieces.map { it.node }, spacing = spacing), result.missingLabel)
}

/**
 * Returns `true` when the code always draws exactly as many children as [figma] has. The design's groups then already
 * stand for one Compose child each, e.g. `Title(); TextField(); repeat(2) { Option() }` against four layers where the
 * text field is a group of its own.
 */
private fun hasExactlyAsManyChildren(figma: ContainerNode, composeChildren: List<LayoutNode>): Boolean {
    val drawn = ChildCountRange.of(composeChildren)
    return drawn.min == drawn.max && drawn.contains(figma.children.size.toLong())
}

/**
 * Pairs the pieces of a fold with the Compose children, to check whether the fold fits before it is used.
 *
 * @param candidate Folded children of [original].
 * @param compose Visual Compose children.
 * @param original Design container before folding.
 * @param hints Design and Compose hints for the pairing.
 */
private fun alignPieces(
    candidate: FlatResult,
    compose: List<LayoutNode>,
    original: ContainerNode,
    hints: LayoutMatchHints
): List<ChildAlignmentStep> = SequentialChildAlignmentStrategy().alignWithMetadata(
    figmaChildren = candidate.pieces.map { it.node },
    composeChildren = compose,
    figmaDirection = original.direction,
    matchHints = hints
).steps

/**
 * Opens groups with padding on the main axis when a condition in Compose shows their children, and more nodes then
 * get a partner. For example, a design has `[Name, Group(8dp above) > [Label, Options]]` and the code has
 * `Text(name); if (canChoose) { Text("Label"); Row { ... } }`. The 8dp becomes part of the gap after the name.
 *
 * @param figma Design container.
 * @param compose Visual Compose children.
 * @param axis Main axis of both containers.
 * @param marginsAllowed Whether padding in the design may become a gap, see [composeChildrenHaveMainAxisPadding].
 * @param hints Design and Compose hints for the pairing.
 * @return The opened children, or `null` when no group is opened.
 */
private fun openPaddedGroups(
    figma: ContainerNode,
    compose: List<LayoutNode>,
    axis: LayoutAxis,
    marginsAllowed: Boolean,
    hints: LayoutMatchHints
): FlatResult? {
    if (!marginsAllowed || compose.none { it is ChoiceNode }) return null
    val mostChildren = ChildCountRange.of(compose).max ?: return null
    if (mostChildren <= figma.children.size) return null
    val loops = compose.filterIsInstance<RepeatNode>()
    val opened = GroupingFolder(axis, hints, marginsAllowed, mayFlatten = { true }, loops, opensPaddedGroups = true)
        .process(figma, allowEdgeMargins = false) ?: return null
    val hasEdgeMargin = opened.pieces.first().lead != 0f || opened.pieces.last().trail != 0f
    if (hasEdgeMargin || opened.pieces.size <= figma.children.size) return null
    return opened.takeIf { pairsMoreThanUnfolded(it, compose, figma, hints) }
}

/**
 * Opens the groups from [findGroupsWrittenAsSiblings] and keeps the distances between and inside them.
 *
 * @param axis Main direction of [figma].
 * @param marginsAllowed Whether margin frames may be turned into spacing.
 * @return The folded children, or `null` when no group fits or a group draws something and cannot be opened.
 */
private fun openGroupsWrittenAsSiblings(
    figma: ContainerNode,
    compose: List<LayoutNode>,
    axis: LayoutAxis,
    marginsAllowed: Boolean,
    hints: LayoutMatchHints
): FlatResult? {
    val groups = findGroupsWrittenAsSiblings(figma, compose).ifEmpty { return null }
    val folder = GroupingFolder(axis, hints, marginsAllowed, mayFlatten = { node -> groups.any { it === node } }, loops = emptyList())
    val opened = folder.process(figma, allowEdgeMargins = false) ?: return null
    val hasEdgeMargin = opened.pieces.first().lead != 0f || opened.pieces.last().trail != 0f
    return opened.takeIf { !hasEdgeMargin && it.pieces.size == compose.size }
}

/** Returns `true` when fewer nodes are left without a partner in [candidate] than in the design before folding. */
private fun pairsMoreThanUnfolded(
    candidate: FlatResult,
    compose: List<LayoutNode>,
    original: ContainerNode,
    hints: LayoutMatchHints
): Boolean {
    val unfolded = FlatResult(original.children.map { Piece(it, 0f, 0f) }, gaps = emptyList(), changed = false)
    return alignPieces(candidate, compose, original, hints).count { it.isUnpaired } <
        alignPieces(unfolded, compose, original, hints).count { it.isUnpaired }
}

/** Opens a group around one missing label when its neighboring elements establish the alignment. */
private fun exposeSingleMissingText(
    candidate: FlatResult,
    compose: List<LayoutNode>,
    original: ContainerNode,
    hints: LayoutMatchHints
): FlatResult? {
    val steps = alignPieces(candidate, compose, original, hints)
    val missing = steps.filterIsInstance<ChildAlignmentStep.UnmatchedFigma>().singleOrNull() ?: return null
    if (steps.count { it is ChildAlignmentStep.MatchedPair } != compose.size) return null
    val index = steps.indexOf(missing)
    val before = steps.getOrNull(index - 1) as? ChildAlignmentStep.MatchedPair ?: return null
    val after = steps.getOrNull(index + 1) as? ChildAlignmentStep.MatchedPair ?: return null
    val left = compareSiblings(before.figma, before.compose, hints.compose)
    val right = compareSiblings(after.figma, after.compose, hints.compose)
    if (!left.isCompatibleWithoutConflict || !right.isCompatibleWithoutConflict ||
        (!left.hasSemanticMatch && !right.hasSemanticMatch)
    ) return null

    val text = singleWrappedText(missing.figma, hints) ?: return null
    return FlatResult(candidate.pieces.map { piece ->
        if (piece.node === missing.figma) Piece(text, piece.lead, piece.trail) else piece
    }, candidate.gaps, candidate.changed, missingLabel = text)
}

/** Exposes the label only when the normal single-child wrapper checks allow it. */
private fun singleWrappedText(node: LayoutNode, hints: LayoutMatchHints): TextNode? {
    val text = singleChildChain(node).take(MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH + 1).last() as? TextNode ?: return null
    return unwrapUnstyledFigmaLeafWrapper(node, text, hints) as? TextNode
}

/**
 * Accepts a flattened same-direction group when every required Compose child pairs cleanly with the
 * flattened pieces and any remaining unmatched Figma nodes are original outer siblings (such as
 * trailing icons on an outer row that the Compose row omits), which will still be reported as missing.
 */
private fun fitsFlattenedWithOuterExtras(
    candidate: FlatResult,
    composeChildren: List<LayoutNode>,
    figma: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (candidate.pieces.size <= figma.children.size) return false
    val steps = alignPieces(candidate, composeChildren, figma, matchHints)
    var matchedCount = 0
    var hasOuterMissing = false
    for (step in steps) {
        when (step) {
            is ChildAlignmentStep.MatchedPair -> matchedCount++
            is ChildAlignmentStep.SkippedOptionalCompose -> Unit
            is ChildAlignmentStep.UnmatchedFigma -> {
                if (figma.children.none { it === step.figma }) return false
                hasOuterMissing = true
            }
            else -> return false
        }
    }
    return matchedCount == composeChildren.count { !it.isOptional } && hasOuterMissing
}

/**
 * Flattens an unpadded Figma container whose leading child is a padded, undecorated same-direction
 * group (such as `Ingredient > [Completable list item (padded), trailing icon]`) when every
 * required Compose child pairs cleanly with the flattened children and remaining unmatched nodes
 * belong to the outer layer (so trailing icons are still reported as missing).
 *
 * Promotes the inner group's padding onto the flattened container and preserves both inner and
 * outer gap values via [Spacing.Variable] (or [Spacing.Uniform] when equal).
 */
private fun foldPaddedFirstGroupWithOuterExtras(
    figma: ContainerNode,
    composeChildren: List<LayoutNode>,
    matchHints: LayoutMatchHints
): FigmaGroupingFold? {
    if (!figma.padding.isAbsentOrZero() || figma.children.size < 2 || composeChildren.size < 2) return null
    val first = figma.children.first() as? ContainerNode ?: return null
    if (first.direction != figma.direction || first.children.size < 2) return null
    if (first.padding.isAbsentOrZero() || !isUnstyledStaticContainer(first, matchHints)) return null
    val flattenedChildren = first.children + figma.children.drop(1)
    val dummyPieces = flattenedChildren.map { Piece(it, 0f, 0f) }
    val allGaps = uniformGapsOf(first) + uniformGapsOf(figma)
    val candidate = FlatResult(dummyPieces, allGaps, changed = true)
    if (!fitsFlattenedWithOuterExtras(candidate, composeChildren, figma, matchHints)) return null
    val spacing = if (allGaps.isEmpty()) figma.spacing else IrValue.Known(spacingFromGaps(allGaps))
    return FigmaGroupingFold(
        figma.copy(children = flattenedChildren, padding = first.padding, spacing = spacing)
    )
}

/** Reads the gaps of [container]. Only one distance between all children is read, and other gaps are `null`. */
private fun uniformGapsOf(container: ContainerNode): List<Float?> {
    val count = container.children.size - 1
    return (container.spacing.knownValue() as? Spacing.Uniform)?.fixedGaps(count) ?: List(count) { null }
}

/** Accepts a shorter sequence when only optional Compose nodes or untouched design siblings remain. */
private fun fitsChildSequence(
    candidate: FlatResult,
    composeChildren: List<LayoutNode>,
    figma: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (candidate.pieces.size == composeChildren.size) return true
    if (candidate.pieces.size !in composeChildren.count { !it.isOptional } until composeChildren.size) return false
    val steps = alignPieces(candidate, composeChildren, figma, matchHints)
    return steps.all { step ->
        when (step) {
            is ChildAlignmentStep.MatchedPair, is ChildAlignmentStep.SkippedOptionalCompose -> true
            is ChildAlignmentStep.UnmatchedFigma -> figma.children.any { it === step.figma }
            else -> false
        }
    }
}

/**
 * A known one-sided Compose inset can represent the same margin. Interior padding on multiple
 * edges, or a modifier that could not be read, does not identify a margin.
 */
private fun composeChildrenHaveMainAxisPadding(
    children: List<LayoutNode>,
    axis: LayoutAxis
): Boolean {
    val nodes = children.flatMap { if (it is RepeatNode) it.nodes else listOf(it) }
    return nodes.any { node ->
        val padding = (node as? ContainerNode)?.padding?.knownValue() ?: return@any false
        val edgeValues = PaddingEdge.entries.associateWith { padding.effectiveDp(it).knownValue() }
        val paddedEdge = edgeValues.entries.singleOrNull { (it.value ?: 0f) > 0f }
        paddedEdge?.key in axis.edges && edgeValues.values.none { it == null }
    }
}

/**
 * Returns `true` when [group] is the design of one item of [loop] and not a list of items. The first node of the
 * loop's item then has the same direction and the same children in the same order. For example, a design column
 * `[Row, Divider]` is one item of `sections.forEach { Column { Row { ... }; HorizontalDivider() } }`. An item that
 * has a loop of its own can hold any number of layers, see [isSectionWithOwnLoop].
 *
 * @param group Design container with the direction of its parent.
 * @param loop Compose loop in the container that is compared with the parent.
 * @param matchHints Hints used to fold the wrappers of both sides.
 */
internal fun isOneLoopItem(group: ContainerNode, loop: RepeatNode, matchHints: LayoutMatchHints): Boolean {
    val head = loop.nodes.firstOrNull() ?: return false
    val item = prepareCandidatePair(group, head, matchHints).compose as? ContainerNode ?: return false
    if (item.direction.knownValue() != group.direction.knownValue()) return false
    val content = filterVisualComposeNodes(item.children)
    if (isSectionWithOwnLoop(group, content)) return true
    if (content.size < 2 || content.size != group.children.size || content.any { it is RepeatNode }) return false
    return group.children.zip(content).all { (layer, node) -> isSameItemPart(layer, node, matchHints) }
}

/**
 * Returns `true` when [group] is a section whose last part is a loop of its own, e.g. a heading and its rows in
 * `sections.forEach { Column { Text(it.title); it.rows.forEach { Row { ... } } } }`. The layers after the heading must
 * all be containers in the direction of the inner loop's item. That direction must differ from the group's, because
 * a layer in the same direction can be a section as well as a row.
 *
 * @param group Design container that may be one section.
 * @param content Visual children of the outer loop's item.
 */
private fun isSectionWithOwnLoop(group: ContainerNode, content: List<LayoutNode>): Boolean {
    val loop = content.lastOrNull()?.let { innerLoopOf(it, group) } ?: return false
    val itemDirection = (loop.nodes.singleOrNull() as? ContainerNode)?.direction?.knownValue() ?: return false
    if (itemDirection == group.direction.knownValue()) return false
    val lead = content.dropLast(1)
    if (lead.any { it is RepeatNode }) return false
    // The optional nodes before the loop may be left out of the design, so each possible count is tried.
    return (lead.count { !it.isOptional }..lead.size).any { leadCount ->
        val rows = group.children.drop(leadCount)
        val fitsLead = group.children.zip(lead.takeLast(leadCount)).all { (layer, node) -> isStructurallyCompatible(layer, node) }
        fitsLead && rows.isNotEmpty() && rows.all { (it as? ContainerNode)?.direction?.knownValue() == itemDirection }
    }
}

/** Returns the loop in [node], also when it is the only content of an unstyled `Column` or `Row` in the direction of [group]. */
private fun innerLoopOf(node: LayoutNode, group: ContainerNode): RepeatNode? {
    if (node is RepeatNode) return node
    if (node !is ContainerNode || node.direction != group.direction || !node.style.isUnset) return null
    return filterVisualComposeNodes(node.children).singleOrNull() as? RepeatNode
}

/** Returns `true` when [layer] and [node] have the same kind of content, and the same direction when both are containers. */
private fun isSameItemPart(layer: LayoutNode, node: LayoutNode, matchHints: LayoutMatchHints): Boolean {
    // A line in the design can be a padded box around a divider in Compose.
    if (layer is LeafNode) return isStructurallyCompatible(layer, soleContentOf(node))
    val (figma, compose) = prepareCandidatePair(layer, node, matchHints)
    if (!isStructurallyCompatible(figma, compose)) return false
    return figma !is ContainerNode || compose !is ContainerNode || figma.direction == compose.direction
}

/** A child node plus the margins (dp) that were folded off its sides. */
private class Piece(val node: LayoutNode, var lead: Float, var trail: Float)

/** Folded children with the gaps between them. */
private class FlatResult(
    val pieces: List<Piece>,
    val gaps: List<Float?>,
    val changed: Boolean,
    val missingLabel: TextNode? = null
)

/**
 * Walks one Figma container, unwrapping margin frames and flattening same-direction groups while
 * accumulating the effective gap between every pair of resulting siblings.
 */
private class GroupingFolder(
    private val axis: LayoutAxis,
    private val matchHints: LayoutMatchHints,
    private val marginsAllowed: Boolean,
    private val mayFlatten: (ContainerNode) -> Boolean,
    private val loops: List<RepeatNode>,
    private val opensPaddedGroups: Boolean = false
) {

    /**
     * Folds the children of [container].
     *
     * @param container Container whose direction is the main direction of [axis].
     * @param allowEdgeMargins Whether margins on the first or last child may be handed to the caller.
     * @return Folded pieces and gaps, or `null` when spacing cannot be resolved statically.
     */
    fun process(container: ContainerNode, allowEdgeMargins: Boolean): FlatResult? {
        val children = container.children
        val baseGaps = baseGapsOf(container) ?: return null
        var changed = false
        val pieces = mutableListOf<Piece>()
        val gaps = mutableListOf<Float?>()
        for ((index, child) in children.withIndex()) {
            var node = child
            var lead = 0f
            var trail = 0f
            val margin = if (marginsAllowed) findFigmaMarginWrapper(child, axis, matchHints) else null
            // A margin on the outer edge of the first/last child has no sibling gap to join.
            if (margin != null &&
                (margin.start == 0f || if (index > 0) baseGaps[index - 1] != null else allowEdgeMargins) &&
                (margin.end == 0f || if (index < children.lastIndex) baseGaps[index] != null else allowEdgeMargins)
            ) {
                node = margin.inner
                lead = margin.start
                trail = margin.end
                changed = true
            }
            val group = (node as? ContainerNode)?.takeIf { mayFlatten(it) && canFlatten(it) }
            val sub = group?.let { process(it, allowEdgeMargins = true) }
            val added = if (sub != null) {
                changed = true
                sub.pieces.first().lead += lead + paddingDp(group, axis.startEdge)
                sub.pieces.last().trail += trail + paddingDp(group, axis.endEdge)
                sub.pieces
            } else {
                listOf(Piece(node, lead, trail))
            }
            if (pieces.isNotEmpty()) {
                val marginDp = pieces.last().trail + added.first().lead
                val baseGap = baseGaps[index - 1]
                // Leave the margin visible when there is no fixed gap to validate it against.
                if (baseGap == null && marginDp != 0f) return null
                val gap = baseGap?.plus(marginDp)
                gaps.add(gap)
            }
            pieces.addAll(added)
            if (sub != null) gaps.addAll(sub.gaps)
        }
        return FlatResult(pieces, gaps, changed)
    }

    /** Reads the per-gap distances of [container] when they are uniform or variable literals. */
    private fun baseGapsOf(container: ContainerNode): List<Float?>? {
        val gapCount = (container.children.size - 1).coerceAtLeast(0)
        if (gapCount == 0) return emptyList()
        if (container.alignment.primary.knownValue()?.isDistributed == true) {
            return List(gapCount) { null }
        }
        return container.spacing.knownValue()?.fixedGaps(gapCount)
    }

    /** Returns the padding of [group] on [edge]. [canFlatten] has checked that it can be read. */
    private fun paddingDp(group: ContainerNode, edge: PaddingEdge): Float =
        group.padding.knownValue()?.effectiveDp(edge)?.knownValue() ?: 0f

    /**
     * Returns `true` when [node] draws nothing and only has padding before its first and after its last child, e.g. a
     * design column `[Label, Options]` with 8dp at the top. That padding is part of the distance to its neighbours.
     */
    private fun hasOnlyMainAxisPadding(node: ContainerNode): Boolean {
        if (node.children.size < 2 || !isUnstyledStaticContainer(node, matchHints)) return false
        val padding = node.padding.knownValue() ?: return false
        return PaddingEdge.entries.all { edge ->
            val dp = padding.effectiveDp(edge).knownValue()
            if (edge in axis.edges) dp != null else dp == 0f
        }
    }

    /** Returns `true` when [node] only groups its children in this fold's direction with a plain start alignment. */
    private fun canFlatten(node: ContainerNode): Boolean {
        if (node.isOverlayOrScrollable || node.children.isEmpty()) return false
        // With a loop, a single-child container is a loop item; only multi-item containers are lists.
        if (loops.isNotEmpty() && node.children.size < 2) return false
        if (node.direction.knownValue() != axis.direction) return false
        if (!isNeutralInnerContainer(node, matchHints) && !(opensPaddedGroups && hasOnlyMainAxisPadding(node))) return false
        if (loops.any { isOneLoopItem(node, it, matchHints) }) return false
        val primary = node.alignment.primary.knownValue()
        return primary == null || primary == PrimaryAlignment.START
    }
}

/**
 * Separates an undecorated trailing Figma group (for example `[LeadLabel, TailGroup]`, a 1-child
 * trailing wrapper, or a flat multi-child trailing group) when Compose places those trailing
 * elements directly at the end of the enclosing container. Preserves the group's inner spacing as
 * the gap between the separated lead element and the tail.
 *
 * @param figma Enclosing Figma [ContainerNode] after wrapper folding.
 * @param compose Enclosing Compose [ContainerNode] after Compose folding.
 * @param matchHints Design section hints confirming undecorated frames.
 * @return [figma] with the trailing group opened when structurally compatible, or [figma] unchanged.
 */
internal fun separateTrailingGroup(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): ContainerNode {
    val axis = LayoutAxis.of(figma.direction.knownValue()) ?: return figma
    if (!axis.isPrimaryIn(compose.direction) || figma.children.isEmpty()) return figma

    val design = figma.children.lastOrNull() as? ContainerNode ?: return figma
    if (!isPlainTrailingGroup(design, axis, matchHints)) return figma

    val visualCompose = filterVisualComposeNodes(compose.children)
    if (visualCompose.isEmpty()) return figma

    return when {
        design.children.size == 1 -> unwrapTrailingSingle(figma, design, visualCompose, matchHints)
        design.children.size == 2 -> splitTwoChildTrailingGroup(figma, design, visualCompose, matchHints)
        else -> splitFlatTrailingGroup(figma, design, visualCompose, axis.direction, matchHints)
    }
}

/**
 * Handles a 1-child undecorated trailing wrapper (with optional leading margin) inside a
 * `SPACE_BETWEEN` parent by exposing its inner node when Compose's trailing slot is compatible.
 *
 * The wrapper stays when the Compose slot has the same two layers as the wrapper. Example: a
 * design `Next week` frame (48dp, holding a 24dp icon frame) and a Compose
 * `IconButton { Icon() }` pair as button and frame, not as button and icon frame.
 */
private fun unwrapTrailingSingle(
    figma: ContainerNode,
    design: ContainerNode,
    visualCompose: List<LayoutNode>,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (figma.alignment.primary.knownValue() != PrimaryAlignment.SPACE_BETWEEN) return figma
    val lastCompose = visualCompose.last()
    val prevCompose = visualCompose.getOrNull(visualCompose.lastIndex - 1)
    val designChild = design.children.single()
    val targetCompose = when {
        unwrapToFit(designChild, lastCompose, matchHints) != null -> lastCompose
        lastCompose.isOptional && prevCompose != null -> prevCompose
        else -> return figma
    }
    val singleDesign = unwrapToFit(designChild, targetCompose, matchHints) ?: return figma
    if (wrapsLikeComposeSlot(design, targetCompose, matchHints)) return figma
    return figma.copy(children = figma.children.dropLast(1) + singleDesign)
}

/**
 * Returns `true` when the design wrapper and the Compose slot have the same two layers: the slot
 * is a container with one visual child that fits the wrapper's child. Then the wrapper itself is
 * the slot's partner, e.g. a `Next week` frame holding an icon frame against `IconButton { Icon() }`.
 *
 * @param design Undecorated 1-child trailing design wrapper.
 * @param compose Compose node in the trailing slot.
 * @param matchHints Design section hints for unwrapping the wrapper's child.
 */
private fun wrapsLikeComposeSlot(design: ContainerNode, compose: LayoutNode, matchHints: LayoutMatchHints): Boolean {
    if (compose !is ContainerNode) return false
    val composeChild = filterVisualComposeNodes(compose.children).singleOrNull() ?: return false
    return unwrapToFit(design.children.single(), composeChild, matchHints) != null
}

/**
 * Takes the unstyled frames off [design] and returns the result when it has the same kind of content as
 * [compose], e.g. `Frame > Icon` against `Icon(...)`. Returns `null` when they do not fit.
 */
private fun unwrapToFit(design: LayoutNode, compose: LayoutNode, matchHints: LayoutMatchHints): LayoutNode? =
    unwrapUnstyledFigmaLeafWrapper(design, compose, matchHints)
        .takeIf { isStructurallyCompatible(it, compose) }

/**
 * Returns `true` when the design already has a child for every Compose child and the last two are always
 * shown, e.g. `[Header, List]` against `Column { Header(); Column { items.forEach { ... } } }`. The sides then
 * line up one to one, and the trailing group stays whole.
 */
private fun linesUpWithoutSplit(figma: ContainerNode, visualCompose: List<LayoutNode>): Boolean =
    visualCompose.size <= figma.children.size && visualCompose.takeLast(2).none { it.isOptional }

/**
 * Splits a 2-child undecorated trailing group `[lead, tail]` into two direct children when
 * Compose's trailing pair is structurally compatible and would otherwise mismatch child counts.
 */
private fun splitTwoChildTrailingGroup(
    figma: ContainerNode,
    design: ContainerNode,
    visualCompose: List<LayoutNode>,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (visualCompose.size < 2) return figma
    val composeTail = visualCompose.last()
    val composeLead = visualCompose[visualCompose.lastIndex - 1]
    if (linesUpWithoutSplit(figma, visualCompose)) return figma
    val designLead = unwrapToFit(design.children[0], composeLead, matchHints) ?: return figma
    val designTail = unwrapToFit(design.children[1], composeTail, matchHints) ?: return figma
    val gaps = splitTrailingGaps(figma, design) ?: return figma
    return figma.copy(children = figma.children.dropLast(1) + designLead + designTail, spacing = gaps)
}

/**
 * Splits a flat 3+-child undecorated trailing group `[lead, t1, t2, ...]` into `lead` plus a
 * tail container `[t1, t2, ...]` when Compose pairs `lead` with a nested tail container.
 */
private fun splitFlatTrailingGroup(
    figma: ContainerNode,
    design: ContainerNode,
    visualCompose: List<LayoutNode>,
    direction: LayoutDirection,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (design.children.size < 3 || visualCompose.size < 2) return figma
    val composeTail = visualCompose.last() as? ContainerNode ?: return figma
    val composeLead = visualCompose[visualCompose.lastIndex - 1]
    if (linesUpWithoutSplit(figma, visualCompose)) return figma
    if (composeTail.direction.knownValue() != direction || composeTail.children.isEmpty()) return figma
    val tailChildren = filterVisualComposeNodes(composeTail.children)
    if (composeTail.children.none { it is RepeatNode } && tailChildren.size != design.children.size - 1) {
        return figma
    }
    val designLead = unwrapToFit(design.children[0], composeLead, matchHints) ?: return figma
    val firstTailCompose = tailChildren.firstOrNull() ?: return figma
    if (unwrapToFit(design.children[1], firstTailCompose, matchHints) == null) return figma
    val gaps = splitTrailingGaps(figma, design) ?: return figma
    return figma.copy(
        children = figma.children.dropLast(1) + designLead + design.copy(children = design.children.drop(1)),
        spacing = gaps
    )
}

/** Confirms an undecorated trailing group with at most a leading main-axis inset. */
private fun isPlainTrailingGroup(
    group: ContainerNode,
    axis: LayoutAxis,
    matchHints: LayoutMatchHints
): Boolean {
    if (group.isOverlayOrScrollable || group.children.isEmpty()) return false
    if (!isConfirmedUndecorated(group, matchHints)) return false
    if (group.children.size > 1 && !axis.isPrimaryIn(group.direction)) return false
    val padding = group.padding.knownValue() ?: return group.padding == IrValue.Absent
    return PaddingEdge.entries.all { it == axis.startEdge || padding.effectiveDp(it).knownValue() == 0f }
}

/** Preserves declared sibling gaps and moves the group's inner gap out with the lead child. */
private fun splitTrailingGaps(parent: ContainerNode, group: ContainerNode): IrValue<Spacing>? {
    val innerGap = group.spacing.knownValue()?.gapDp(0)?.knownValue() ?: return null
    val existing = parent.spacing.knownValue()
    val flexible = parent.alignment.primary.knownValue()?.isDistributed == true
    if (existing == null && !flexible) return null
    val gaps = List(parent.children.size - 1) { existing?.gapDp(it)?.knownValue() }
    return IrValue.Known(Spacing.Variable(gaps + innerGap))
}
