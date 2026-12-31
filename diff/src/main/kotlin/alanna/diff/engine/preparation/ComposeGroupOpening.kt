package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.spacingFromGaps
import alanna.diff.engine.folding.withoutTabLines
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.ScaffoldContentAlignment
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.engine.scoring.countSharedKnownTexts
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.hasNoKnownPadding

/** A group holds at least this many children. A container with one child is a wrapper, not a group. */
private const val MIN_GROUP_SIZE: Int = 2

/**
 * Opens Compose groups that the design does not have, so their children are paired with the design's children.
 * A group is a `Column` in a `Column` or a `Row` in a `Row` that draws nothing itself. The distance between
 * every two neighbours is kept. Three patterns are opened:
 * 1. **The only content:** `LazyColumn { item { Column { ... } } }` against a design with several sections,
 *    see [openSoleGroup].
 * 2. **Extra groups:** `Column { Column { A(); B() }; C() }` against a design with A, B and C directly in one
 *    frame, see [openExtraGroups].
 * 3. **The body of a scaffold:** `Scaffold(topBar = { Bar() }) { Column { A(); B() } }` against a design with the
 *    bar, A and B directly in one frame, see [openScaffoldBody].
 *
 * @param compose Compose container after wrapper folding.
 * @param figma Design container it is compared with.
 * @param hints Design and Compose hints for the pairing.
 * @return [compose] with the groups opened, or [compose] unchanged.
 */
internal fun openComposeGroups(compose: ContainerNode, figma: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    val axis = LayoutAxis.of(compose.direction.knownValue()) ?: return compose
    if (!axis.isPrimaryIn(figma.direction) || figma.children.size < MIN_GROUP_SIZE) return compose
    if (compose.role == ContainerRole.SCAFFOLD) return openScaffoldBody(compose, figma, axis, hints)
    if (!compose.isPackedAtStart) return compose
    return openExtraGroups(openSoleGroup(compose, figma, axis, hints), figma, axis, hints)
}

/**
 * Opens a group that is the only content of [compose], e.g. one long `Column` in a `LazyColumn`. The design must
 * show texts of the group in at least two of its children, so it divides the same content into sections.
 * The group's own alignment is kept, because it places the children.
 */
private fun openSoleGroup(
    compose: ContainerNode,
    figma: ContainerNode,
    axis: LayoutAxis,
    hints: LayoutMatchHints
): ContainerNode {
    val group = filterVisualComposeNodes(compose.children).singleOrNull() as? ContainerNode ?: return compose
    if (!isPlainGroup(group, axis, hints)) return compose
    val sharedSections = figma.children.count { it is ContainerNode && countSharedKnownTexts(it, group) > 0 }
    if (sharedSections < MIN_GROUP_SIZE) return compose
    return openGroup(compose, group).copy(alignment = group.alignment, spacingLocations = group.spacingLocations)
}

/**
 * Opens the column that holds the body of a scaffold when the design has its children next to the bars. The scaffold
 * is kept when that pairs as many nodes, because [ScaffoldContentAlignment] then projects its sections.
 * The padding that the scaffold gives its body at runtime is left out. A body with padding of its own is not opened.
 */
private fun openScaffoldBody(
    compose: ContainerNode,
    figma: ContainerNode,
    axis: LayoutAxis,
    hints: LayoutMatchHints
): ContainerNode {
    if (compose.children.count { !it.isOverlay } < MIN_GROUP_SIZE) return compose
    val body = compose.children.filterIsInstance<ContainerNode>().singleOrNull(::isScaffoldBody) ?: return compose
    val plainBody = if (hasNoKnownPadding(body.padding)) body.copy(padding = IrValue.Absent) else body
    if (!isPlainGroup(plainBody, axis, hints, isLast = true) || !placesChildrenLike(body, compose, axis.opposite)) return compose
    val opened = openGroup(compose, body)
    // Lines that a tab row in the body draws itself do not count as missing.
    val design = withoutTabLines(figma, opened)
    return if (unpairedSteps(design, opened, hints).size < unpairedSteps(design, compose, hints).size) opened else compose
}

/** Returns `true` for a plain layout that is not placed on top of the body and does not only hold floating buttons. */
private fun isScaffoldBody(node: ContainerNode): Boolean =
    node.role == ContainerRole.LAYOUT && !node.isOverlay && !node.isOptional &&
        node.children.any { (it as? ContainerNode)?.role != ContainerRole.FLOATING_ACTION_BUTTON }

/**
 * Opens each group in [compose] as long as the design has more children than the code and the opened children
 * pair better with them, see [pairsBetter].
 */
private fun openExtraGroups(
    compose: ContainerNode,
    figma: ContainerNode,
    axis: LayoutAxis,
    hints: LayoutMatchHints
): ContainerNode {
    var result = compose
    for (group in filterVisualComposeNodes(compose.children).filterIsInstance<ContainerNode>()) {
        if (figma.children.size <= filterVisualComposeNodes(result.children).size) return result
        val isLast = result.children.lastOrNull { !it.isOverlay } === group
        if (!isPlainGroup(group, axis, hints, isLast) || !placesChildrenLike(group, compose, axis.opposite)) continue
        val opened = openGroup(result, group)
        if (pairsBetter(figma, before = result, after = opened, group = group, hints = hints)) result = opened
    }
    return result
}

/**
 * Returns `true` when [group] only puts its children after each other: it has the direction of [axis], draws
 * nothing, has no padding and has no size of its own except filling the width.
 *
 * @param isLast Whether [group] is the last child of its parent. It may then also fill the rest of the space along
 * [axis], because its children get the same space without the group.
 */
private fun isPlainGroup(
    group: ContainerNode,
    axis: LayoutAxis,
    hints: LayoutMatchHints,
    isLast: Boolean = false
): Boolean {
    if (!axis.isPrimaryIn(group.direction) || !group.isPackedAtStart) return false
    if (group.role != null && group.role != ContainerRole.LAYOUT) return false
    if (group.isOptional || group.isOverlayOrScrollable || group.hasUnreadModifier) return false
    if (!group.style.isUnset || !group.padding.isAbsentOrZero() || !group.margin.isAbsentOrZero()) return false
    val fillAxes = if (isLast) listOf(axis.opposite, axis) else listOf(axis.opposite)
    if (hints.compose.navigationRegion(group) != null || !hasNoSizeExceptFill(group, fillAxes)) return false
    return filterVisualComposeNodes(group.children).size >= MIN_GROUP_SIZE
}

/** Returns `true` when [group] has no constraints, apart from filling its parent on [fillAxes]. */
private fun hasNoSizeExceptFill(group: ContainerNode, fillAxes: List<LayoutAxis>): Boolean {
    val rest = fillAxes.fold(group.constraints) { constraints, axis ->
        val size = axis.sizingOf(group)
        if (size != IrValue.Absent && size.knownValue() !is SizingRule.FILL) return false
        when (axis) {
            LayoutAxis.HORIZONTAL -> constraints.copy(horizontal = IrValue.Absent)
            LayoutAxis.VERTICAL -> constraints.copy(vertical = IrValue.Absent)
        }
    }
    return rest.copy(widthLocation = null, heightLocation = null) == SizingConstraints()
}

/**
 * Returns `true` when opening [group] does not move its children on [crossAxis]: it aligns them like [parent],
 * or every child fills the width and has no room to move.
 */
private fun placesChildrenLike(group: ContainerNode, parent: ContainerNode, crossAxis: LayoutAxis): Boolean =
    group.alignment.counter == parent.alignment.counter ||
        filterVisualComposeNodes(group.children).flatMap(::shownNodes)
            .all { crossAxis.sizingOf(it).knownValue() is SizingRule.FILL }

/** Returns the nodes a condition or loop can show, or [node] itself. */
private fun shownNodes(node: LayoutNode): List<LayoutNode> = when (node) {
    is ChoiceNode -> node.branches.flatMap { it.nodes }.flatMap(::shownNodes)
    is RepeatNode -> node.nodes.flatMap(::shownNodes)
    else -> listOf(node)
}

/** `true` when the children follow each other from the start, so each distance is the container's spacing. */
private val ContainerNode.isPackedAtStart: Boolean
    get() = alignment.primary == IrValue.Absent || alignment.primary.knownValue() == PrimaryAlignment.START

/** Replaces [group] with its children in [parent] and keeps the distance of every gap. */
private fun openGroup(parent: ContainerNode, group: ContainerNode): ContainerNode {
    val index = parent.children.indexOfFirst { it === group }
    val outerGaps = gapsOf(parent)
    return parent.copy(
        children = parent.children.take(index) + group.children + parent.children.drop(index + 1),
        spacing = IrValue.Known(spacingFromGaps(outerGaps.take(index) + gapsOf(group) + outerGaps.drop(index)))
    )
}

/** Reads the distance after each child but the last. A `null` gap has no known distance and is not compared. */
private fun gapsOf(container: ContainerNode): List<Float?> = List((container.children.size - 1).coerceAtLeast(0)) { index ->
    when (val spacing = container.spacing) {
        is IrValue.Known -> spacing.value.gapDp(index).knownValue()
        is IrValue.Unknown -> null
        IrValue.Absent -> 0f
    }
}

/**
 * Returns `true` when every required child of the opened [group] gets a design partner, and fewer nodes in total
 * are left without one than before.
 */
private fun pairsBetter(
    figma: ContainerNode,
    before: ContainerNode,
    after: ContainerNode,
    group: ContainerNode,
    hints: LayoutMatchHints
): Boolean {
    val unpairedAfter = unpairedSteps(figma, after, hints)
    val leavesGroupChild = unpairedAfter.any { step ->
        val compose = when (step) {
            is ChildAlignmentStep.UnmatchedCompose -> step.compose
            is ChildAlignmentStep.TypeMismatch -> step.compose
            else -> null
        }
        group.children.any { it === compose }
    }
    return !leavesGroupChild && unpairedAfter.size < unpairedSteps(figma, before, hints).size
}

/** Pairs the children of both containers and returns the steps where a node has no fitting partner. */
private fun unpairedSteps(figma: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): List<ChildAlignmentStep> =
    SequentialChildAlignmentStrategy().alignWithMetadata(
        figmaChildren = figma.children,
        composeChildren = filterVisualComposeNodes(compose.children),
        figmaDirection = figma.direction,
        matchHints = hints
    ).steps.filter {
        it is ChildAlignmentStep.UnmatchedFigma ||
            it is ChildAlignmentStep.UnmatchedCompose ||
            it is ChildAlignmentStep.TypeMismatch
    }
