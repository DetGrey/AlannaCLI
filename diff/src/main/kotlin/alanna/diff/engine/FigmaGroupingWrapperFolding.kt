package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.knownValue
import kotlin.math.abs

private const val GAP_EQUALITY_EPSILON_DP: Float = 0.001f

/** A comparison-only Figma container, with the specific missing label if folding exposed one. */
internal data class FigmaGroupingFold(val container: ContainerNode, val missingLabel: TextNode? = null)

/**
 * Normalizes Figma grouping wrappers of [figma] against the Compose container [compose] during diffing,
 * leaving `--dump-ir=figma` untouched. Two patterns are folded:
 * 1. **Margin wrappers:** an undecorated single-child frame whose only padding sits on the main axis
 *    (CSS `margin-top` exported as a frame). The margin is added to the gap between siblings, so it is
 *    compared with the Compose `spacing` instead of being matched as a separate layer.
 * 2. **Same-direction groups:** an undecorated, unpadded child container with the parent's direction
 *    (for example two sub-rows inside a `Row`) is flattened into the parent when Compose declares a
 *    loop (`RepeatNode`) or enough flat children to align the groups, including a single missing child.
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
    val direction = figma.direction.knownValue() ?: return original
    if (direction == LayoutDirection.STACK || direction != compose.direction.knownValue() || figma.children.isEmpty()) return original
    // Scaffold sections are projected by ScaffoldContentAlignment, which needs the original wrappers.
    if (compose.role == ContainerRole.SCAFFOLD) return original
    val composeChildren = filterVisualComposeNodes(compose.children)
    val hasRepeat = composeChildren.any { it is RepeatNode }
    val flattenAllowed = hasRepeat || (composeChildren.size >= 2 && composeChildren.size >= figma.children.size)
    val marginsAllowed = !composeChildrenHaveMainAxisPadding(composeChildren, direction)

    fun run(flatten: Boolean): FlatResult? =
        GroupingFolder(direction, matchHints, marginsAllowed, flatten, hasRepeat).process(figma, allowEdgeMargins = false)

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
    val result = flattened ?: run(false)
    if (result == null || !result.changed) {
        return foldPaddedFirstGroupWithOuterExtras(figma, composeChildren, matchHints) ?: original
    }

    val gaps = result.gaps
    val firstGap = gaps.firstOrNull()
    val spacing: IrValue<Spacing> = when {
        gaps.isEmpty() -> figma.spacing
        firstGap != null && gaps.all { it != null && abs(it - firstGap) < GAP_EQUALITY_EPSILON_DP } ->
            IrValue.Known(Spacing.Uniform(firstGap))
        else -> IrValue.Known(Spacing.Variable(gaps))
    }
    return FigmaGroupingFold(figma.copy(children = result.pieces.map { it.node }, spacing = spacing), result.missingLabel)
}

/** Opens a group around one missing label when its neighboring elements establish the alignment. */
private fun exposeSingleMissingText(
    candidate: FlatResult,
    compose: List<LayoutNode>,
    original: ContainerNode,
    hints: LayoutMatchHints
): FlatResult? {
    val steps = SequentialChildAlignmentStrategy().alignWithMetadata(
        figmaChildren = candidate.pieces.map { it.node },
        composeChildren = compose,
        figmaDirection = original.direction,
        matchHints = hints
    ).steps
    val missing = steps.filterIsInstance<ChildAlignmentStep.UnmatchedFigma>().singleOrNull() ?: return null
    if (steps.count { it is ChildAlignmentStep.MatchedPair } != compose.size) return null
    val index = steps.indexOf(missing)
    val before = steps.getOrNull(index - 1) as? ChildAlignmentStep.MatchedPair ?: return null
    val after = steps.getOrNull(index + 1) as? ChildAlignmentStep.MatchedPair ?: return null
    val scorer = NodeSimilarityScorer
    val left = scorer.compareSiblings(before.figma, before.compose, hints.compose)
    val right = scorer.compareSiblings(after.figma, after.compose, hints.compose)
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
    var child = node
    repeat(2) { child = (child as? ContainerNode)?.children?.singleOrNull() ?: child }
    val text = child as? TextNode ?: return null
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
    val alignment = SequentialChildAlignmentStrategy().alignWithMetadata(
        figmaChildren = candidate.pieces.map { it.node },
        composeChildren = composeChildren,
        figmaDirection = figma.direction,
        matchHints = matchHints
    )
    var matchedCount = 0
    var hasOuterMissing = false
    for (step in alignment.steps) {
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
    if (first.padding.isAbsentOrZero() || !isUndecoratedInnerContainer(first, matchHints)) return null
    val flattenedChildren = first.children + figma.children.drop(1)
    val dummyPieces = flattenedChildren.map { Piece(it, 0f, 0f) }
    val innerGaps = (first.spacing.knownValue() as? Spacing.Uniform)?.let { s ->
        List(first.children.size - 1) { s.valueDp }
    } ?: List(first.children.size - 1) { null }
    val outerGaps = (figma.spacing.knownValue() as? Spacing.Uniform)?.let { s ->
        List(figma.children.size - 1) { s.valueDp }
    } ?: List(figma.children.size - 1) { null }
    val allGaps = innerGaps + outerGaps
    val candidate = FlatResult(dummyPieces, allGaps, changed = true)
    if (!fitsFlattenedWithOuterExtras(candidate, composeChildren, figma, matchHints)) return null
    val firstGap = allGaps.firstOrNull()
    val spacing: IrValue<Spacing> = when {
        allGaps.isEmpty() -> figma.spacing
        firstGap != null && allGaps.all { it != null && abs(it - firstGap) < GAP_EQUALITY_EPSILON_DP } ->
            IrValue.Known(Spacing.Uniform(firstGap))
        else -> IrValue.Known(Spacing.Variable(allGaps))
    }
    return FigmaGroupingFold(
        figma.copy(children = flattenedChildren, padding = first.padding, spacing = spacing)
    )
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
    val alignment = SequentialChildAlignmentStrategy().alignWithMetadata(
        figmaChildren = candidate.pieces.map { it.node },
        composeChildren = composeChildren,
        figmaDirection = figma.direction,
        matchHints = matchHints
    )
    return alignment.steps.all { step ->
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
    direction: LayoutDirection
): Boolean {
    val nodes = children.flatMap { if (it is RepeatNode) it.nodes else listOf(it) }
    val mainEdges = if (direction == LayoutDirection.VERTICAL) setOf(PaddingEdge.TOP, PaddingEdge.BOTTOM)
    else setOf(PaddingEdge.START, PaddingEdge.END)
    return nodes.any { node ->
        val padding = (node as? ContainerNode)?.padding?.knownValue() ?: return@any false
        val edgeValues = PaddingEdge.entries.associateWith { padding.effectiveDp(it).knownValue() }
        val paddedEdge = edgeValues.entries.singleOrNull { (it.value ?: 0f) > 0f }
        paddedEdge?.key in mainEdges && edgeValues.values.none { it == null }
    }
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

/** A single-child margin frame: [start]/[end] main-axis margins around [inner]. */
internal class MarginWrapper(val start: Float, val end: Float, val inner: LayoutNode)

/**
 * Walks one Figma container, unwrapping margin frames and flattening same-direction groups while
 * accumulating the effective gap between every pair of resulting siblings.
 */
private class GroupingFolder(
    private val direction: LayoutDirection,
    private val matchHints: LayoutMatchHints,
    private val marginsAllowed: Boolean,
    private val flattenAllowed: Boolean,
    private val hasRepeat: Boolean
) {

    /**
     * Folds the children of [container].
     *
     * @param container Container whose direction equals [direction].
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
            val margin = if (marginsAllowed) findFigmaMarginWrapper(child, direction, matchHints) else null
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
            val sub = if (flattenAllowed && node is ContainerNode && canFlatten(node)) process(node, true) else null
            val added = if (sub != null) {
                changed = true
                sub.pieces.first().lead += lead
                sub.pieces.last().trail += trail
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
        if (container.alignment.primary.knownValue() == PrimaryAlignment.SPACE_BETWEEN) {
            return List(gapCount) { null }
        }
        return when (val spacing = container.spacing.knownValue()) {
            is Spacing.Uniform -> List(gapCount) { spacing.valueDp }
            is Spacing.Variable -> if (spacing.valuesDp.size >= gapCount) spacing.valuesDp.take(gapCount) else null
            else -> null
        }
    }

    /** Returns `true` when [node] is a neutral container with this fold's direction and a plain start alignment. */
    private fun canFlatten(node: ContainerNode): Boolean {
        if (node.isOverlay || node.isScrollable || node.children.isEmpty()) return false
        // With a loop, a single-child container is a loop item; only multi-item containers are lists.
        if (hasRepeat && node.children.size < 2) return false
        if (node.direction.knownValue() != direction) return false
        if (!isNeutralInnerContainer(node, matchHints)) return false
        val primary = node.alignment.primary.knownValue()
        return primary == null || primary == PrimaryAlignment.START
    }
}

/** Finds an undecorated single-child frame with positive padding on one main-axis edge. */
internal fun findFigmaMarginWrapper(
    node: LayoutNode,
    direction: LayoutDirection,
    matchHints: LayoutMatchHints
): MarginWrapper? {
    if (node !is ContainerNode || node.children.size != 1 || node.isOverlay || node.isScrollable) return null
    val undecorated = matchHints.findDesignSection(node)?.isUndecoratedFrame ?: (node.style == StyleProperties())
    if (!undecorated) return null
    val padding = node.padding.knownValue() ?: return null
    val vertical = direction == LayoutDirection.VERTICAL
    val start = padding.effectiveDp(if (vertical) PaddingEdge.TOP else PaddingEdge.START).knownValue() ?: return null
    val end = padding.effectiveDp(if (vertical) PaddingEdge.BOTTOM else PaddingEdge.END).knownValue() ?: return null
    val crossA = padding.effectiveDp(if (vertical) PaddingEdge.START else PaddingEdge.TOP).knownValue()
    val crossB = padding.effectiveDp(if (vertical) PaddingEdge.END else PaddingEdge.BOTTOM).knownValue()
    if (crossA != 0f || crossB != 0f || start < 0f || end < 0f || (start == 0f) == (end == 0f)) return null
    return MarginWrapper(start, end, node.children.single())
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
    val direction = figma.direction.knownValue() ?: return figma
    if (direction != LayoutDirection.HORIZONTAL && direction != LayoutDirection.VERTICAL) return figma
    if (compose.direction.knownValue() != direction || figma.children.isEmpty()) return figma

    val design = figma.children.lastOrNull() as? ContainerNode ?: return figma
    if (!isPlainTrailingGroup(design, direction, matchHints)) return figma

    val visualCompose = filterVisualComposeNodes(compose.children)
    if (visualCompose.isEmpty()) return figma

    return when {
        design.children.size == 1 -> unwrapTrailingSingle(figma, design, visualCompose, matchHints)
        design.children.size == 2 -> splitTwoChildTrailingGroup(figma, design, visualCompose, matchHints)
        else -> splitFlatTrailingGroup(figma, design, visualCompose, direction, matchHints)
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
    val targetCompose = when {
        NodeSimilarityScorer.isStructurallyCompatible(
            unwrapUnstyledFigmaLeafWrapper(design.children.single(), lastCompose, matchHints),
            lastCompose
        ) -> lastCompose
        lastCompose.isOptional && prevCompose != null -> prevCompose
        else -> return figma
    }
    val singleDesign = unwrapUnstyledFigmaLeafWrapper(design.children.single(), targetCompose, matchHints)
    if (!NodeSimilarityScorer.isStructurallyCompatible(singleDesign, targetCompose)) return figma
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
    val designChild = unwrapUnstyledFigmaLeafWrapper(design.children.single(), composeChild, matchHints)
    return NodeSimilarityScorer.isStructurallyCompatible(designChild, composeChild)
}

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
    if (visualCompose.size <= figma.children.size && !composeTail.isOptional && !composeLead.isOptional) {
        return figma
    }
    val designLead = unwrapUnstyledFigmaLeafWrapper(design.children[0], composeLead, matchHints)
    val designTail = unwrapUnstyledFigmaLeafWrapper(design.children[1], composeTail, matchHints)
    if (!NodeSimilarityScorer.isStructurallyCompatible(designLead, composeLead) ||
        !NodeSimilarityScorer.isStructurallyCompatible(designTail, composeTail)
    ) {
        return figma
    }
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
    // With as many design children as Compose children, the sides already line up one to one, e.g.
    // `[Header, List]` against `Column { Header(); Column { items.forEach { ... } } }`.
    if (visualCompose.size <= figma.children.size && !composeTail.isOptional && !composeLead.isOptional) {
        return figma
    }
    if (composeTail.direction.knownValue() != direction || composeTail.children.isEmpty()) return figma
    val tailChildren = filterVisualComposeNodes(composeTail.children)
    if (composeTail.children.none { it is RepeatNode } && tailChildren.size != design.children.size - 1) {
        return figma
    }
    val designLead = unwrapUnstyledFigmaLeafWrapper(design.children[0], composeLead, matchHints)
    val firstTailCompose = tailChildren.firstOrNull() ?: return figma
    val firstTailDesign = unwrapUnstyledFigmaLeafWrapper(design.children[1], firstTailCompose, matchHints)
    if (!NodeSimilarityScorer.isStructurallyCompatible(designLead, composeLead) ||
        !NodeSimilarityScorer.isStructurallyCompatible(firstTailDesign, firstTailCompose)
    ) {
        return figma
    }
    val gaps = splitTrailingGaps(figma, design) ?: return figma
    return figma.copy(
        children = figma.children.dropLast(1) + designLead + design.copy(children = design.children.drop(1)),
        spacing = gaps
    )
}

/** Confirms an undecorated trailing group with at most a leading main-axis inset. */
private fun isPlainTrailingGroup(
    group: ContainerNode,
    direction: LayoutDirection,
    matchHints: LayoutMatchHints
): Boolean {
    if (group.isScrollable || group.isOverlay || group.children.isEmpty()) return false
    if (matchHints.findDesignSection(group)?.isUndecoratedFrame != true) return false
    if (group.children.size > 1 && group.direction.knownValue() != direction) return false
    val leadingEdge = if (direction == LayoutDirection.VERTICAL) PaddingEdge.TOP else PaddingEdge.START
    val padding = group.padding.knownValue() ?: return group.padding == IrValue.Absent
    return PaddingEdge.entries.all { it == leadingEdge || padding.effectiveDp(it).knownValue() == 0f }
}

/** Preserves declared sibling gaps and moves the group's inner gap out with the lead child. */
private fun splitTrailingGaps(parent: ContainerNode, group: ContainerNode): IrValue<Spacing>? {
    val innerGap = group.spacing.knownValue()?.gapDp(0)?.knownValue() ?: return null
    val existing = parent.spacing.knownValue()
    val flexible = parent.alignment.primary.knownValue() == PrimaryAlignment.SPACE_BETWEEN
    if (existing == null && !flexible) return null
    val gaps = List(parent.children.size - 1) { existing?.gapDp(it)?.knownValue() }
    return IrValue.Known(Spacing.Variable(gaps + innerGap))
}
