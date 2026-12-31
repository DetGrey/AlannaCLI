package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.fixedGaps
import alanna.diff.engine.folding.isConfirmedUndecorated
import alanna.diff.engine.folding.spacingFromGaps
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.paintsOwnEdge

/**
 * Reads the margin of [compose] as padding when the design has the space as padding. A margin lies outside the
 * background and padding inside it, so without a background or border on either side they look the same. For example,
 * `Column(Modifier.padding(8.dp).clip(shape))` keeps the 8dp as margin, while the design frame has 8dp padding.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @return [compose] with the margin as padding, or [compose] unchanged when a side paints or both places are used.
 */
internal fun readMarginAsPadding(design: ContainerNode, compose: ContainerNode): ContainerNode {
    if (design.style.paintsOwnEdge || compose.style.paintsOwnEdge) return compose
    if (compose.margin.isAbsentOrZero() || !compose.padding.isAbsentOrZero()) return compose
    if (!design.margin.isAbsentOrZero() || design.padding.isAbsentOrZero()) return compose
    return compose.copy(padding = compose.margin, margin = IrValue.Absent)
}

/**
 * Opens a design frame that gives several children the same side padding, when the code pads each child instead. For
 * example, the frame `Text(4dp start) > [name, count]` below a picture is written as
 * `Column { Image(); Text(name, Modifier.padding(start = 4.dp)); Text(count, Modifier.padding(start = 4.dp)) }`.
 * The gaps inside and outside the frame are kept.
 *
 * Only one frame may fit. It must draw nothing, have the direction of [design] and pad only the sides across it, and
 * the opened children must line up one to one with the Compose children.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @param hints Design hints that tell which frames draw nothing.
 * @return [design] with the frame opened, or [design] unchanged.
 */
internal fun moveGroupInsetToChildren(design: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    val axis = LayoutAxis.of(design.direction.knownValue()) ?: return design
    if (!axis.isPrimaryIn(compose.direction)) return design
    val index = design.children.indices.singleOrNull { isInsetGroup(design.children[it], axis, hints) } ?: return design
    val group = design.children[index] as? ContainerNode ?: return design

    val composeChildren = filterVisualComposeNodes(compose.children)
    if (composeChildren.any { it is RepeatNode || it is ChoiceNode }) return design
    if (design.children.size - 1 + group.children.size != composeChildren.size) return design
    val partners = composeChildren.subList(index, index + group.children.size)
    if (!partners.all(::isInvisibleBoxWithPadding)) return design

    val outerGaps = design.spacing.knownValue()?.fixedGaps(design.children.size - 1) ?: return design
    val innerGaps = group.spacing.knownValue()?.fixedGaps(group.children.size - 1) ?: return design
    val paddedChildren = group.children.map { withInset(it, group.padding) }
    return design.copy(
        children = design.children.take(index) + paddedChildren + design.children.drop(index + 1),
        spacing = IrValue.Known(spacingFromGaps(outerGaps.take(index) + innerGaps + outerGaps.drop(index)))
    )
}

/**
 * Opens a design frame around the sections of a list, when the code makes the sections with a loop in the list itself
 * and gives each section its own padding. For example, the design has
 * `[Filters, Frame(16dp sides, 24dp between) > [Section, Section]]` and the code has
 * `LazyColumn { item { Filters() }; items(sections) { Column(Modifier.padding(16.dp, 24.dp, 16.dp, 0.dp)) { ... } } }`.
 *
 * The side padding of the frame goes to every section. The distance between two sections goes to the edge where the
 * code's section has its padding, and the frame's first and last padding go to the first and the last section.
 *
 * Only one frame may fit. It must draw nothing, and every layer in it must have the direction of the loop's item. A
 * frame that is one item of the loop is kept, see [isOneLoopItem].
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @param hints Design hints that tell which frames draw nothing.
 * @return [design] with the frame opened, or [design] unchanged.
 */
internal fun moveSectionGroupInsetToItems(design: ContainerNode, compose: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    val axis = LayoutAxis.of(design.direction.knownValue()) ?: return design
    if (!axis.isPrimaryIn(compose.direction) || design.children.size < 2) return design
    // With spacing in the code, the distance between the sections is no padding.
    if (compose.spacing != IrValue.Absent && compose.spacing.knownValue() != Spacing.Uniform(0f)) return design
    val index = design.children.indices.singleOrNull { isPaddedGroup(design.children[it], axis, hints) } ?: return design
    val group = design.children[index] as? ContainerNode ?: return design
    val item = filterVisualComposeNodes(compose.children).filterIsInstance<RepeatNode>()
        .filter { isLoopOverSections(it, group, hints) }
        .singleOrNull()?.nodes?.single() as? ContainerNode ?: return design

    val outerGaps = design.spacing.knownOrZeroGaps(design.children.size - 1) ?: return design
    val innerGaps = group.spacing.knownOrZeroGaps(group.children.size - 1) ?: return design
    val sections = withSectionPadding(group, innerGaps.map { it ?: return design }, axis, item) ?: return design
    val gaps = outerGaps.take(index) + innerGaps.map { 0f } + outerGaps.drop(index)
    return design.copy(
        children = design.children.take(index) + sections + design.children.drop(index + 1),
        spacing = IrValue.Known(spacingFromGaps(gaps))
    )
}

/** Returns `true` when [loop] draws one padded container per item, and each layer in [group] can be such an item. */
private fun isLoopOverSections(loop: RepeatNode, group: ContainerNode, hints: LayoutMatchHints): Boolean {
    val item = loop.nodes.singleOrNull() as? ContainerNode ?: return false
    return isInvisibleBoxWithPadding(item) && !isOneLoopItem(group, loop, hints) &&
        group.children.all { it is ContainerNode && it.direction == item.direction }
}

/**
 * Gives each child of [group] the padding of the group, and the distance to the child before or after it.
 *
 * @param gaps Distances between the children.
 * @param axis Direction of the group.
 * @param item Item of the loop in the code. Its padding tells on which side of a section the distance lies.
 * @return The padded children, or `null` when the group's padding cannot be read.
 */
private fun withSectionPadding(group: ContainerNode, gaps: List<Float>, axis: LayoutAxis, item: ContainerNode): List<LayoutNode>? {
    val padding = group.padding.knownValue() ?: return null
    val firstDp = padding.plainDp(axis.startEdge) ?: return null
    val lastDp = padding.plainDp(axis.endEdge) ?: return null
    val itemPadding = item.padding.knownValue()
    val isPaddedAfter = itemPadding?.plainDp(axis.startEdge) == 0f && itemPadding.plainDp(axis.endEdge) != 0f
    return group.children.mapIndexed { index, child ->
        val beforeDp = if (index == 0) firstDp else gaps[index - 1].takeUnless { isPaddedAfter } ?: 0f
        val afterDp = if (index == gaps.size) lastDp else gaps[index].takeIf { isPaddedAfter } ?: 0f
        val inset = padding.withEdge(axis.startEdge, beforeDp).withEdge(axis.endEdge, afterDp)
        // The box draws nothing, like the group. It keeps the group's ID, so it is not read as a painted section.
        withInset(child, IrValue.Known(inset)).copy(id = group.id)
    }
}

/** Reads the first [count] distances. No spacing is 0dp. */
private fun IrValue<Spacing>.knownOrZeroGaps(count: Int): List<Float?>? =
    if (this == IrValue.Absent) List(count) { 0f } else knownValue()?.fixedGaps(count)

/** Returns `true` for a frame that draws nothing and pads at least one side across [axis] of two or more children. */
private fun isPaddedGroup(node: LayoutNode, axis: LayoutAxis, hints: LayoutMatchHints): Boolean {
    val group = node as? ContainerNode ?: return false
    if (group.children.size < 2 || !axis.isPrimaryIn(group.direction)) return false
    if (group.isOverlayOrScrollable || !isConfirmedUndecorated(group, hints)) return false
    val padding = group.padding.knownValue() ?: return false
    return axis.opposite.edges.any { (padding.plainDp(it) ?: 0f) > 0f }
}

/** Returns `true` for a frame that draws nothing and only pads the sides across [axis] of at least two children. */
private fun isInsetGroup(node: LayoutNode, axis: LayoutAxis, hints: LayoutMatchHints): Boolean {
    if (!isPaddedGroup(node, axis, hints)) return false
    val padding = (node as ContainerNode).padding.knownValue() ?: return false
    return axis.edges.all { padding.plainDp(it) == 0f }
}

/** Returns `true` for a node such as `Text(name, Modifier.padding(start = 4.dp))`, which is read as a box around the text. */
private fun isInvisibleBoxWithPadding(node: LayoutNode): Boolean =
    node is ContainerNode && !node.style.paintsOwnEdge && !node.padding.isAbsentOrZero()

/** Puts [content] in a box with [padding], the same form as a padded element in the code. */
private fun withInset(content: LayoutNode, padding: IrValue<PaddingValues>): ContainerNode = ContainerNode(
    direction = IrValue.Known(LayoutDirection.STACK),
    padding = padding,
    children = listOf(content),
    id = content.id,
    name = content.name
)

/**
 * Moves the padding of a design column onto its children when the code puts them in a box on top of each other. For
 * example, the design has a picture above a panel in a frame with 8dp padding, and the code has
 * `Box { Column(Modifier.padding(8.dp)) { Picture() }; Panel(Modifier.align(Alignment.BottomCenter)) }`.
 * The side padding goes to every child, the top to the first and the bottom to the last. A layout weight is left
 * out, because a box does not share its height between its children.
 *
 * The space becomes padding on a child whose Compose partner draws no edge, and margin on any other child.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @return [design] with the padding moved, or [design] unchanged when the children do not line up.
 */
internal fun moveColumnPaddingToLayers(design: ContainerNode, compose: ContainerNode): ContainerNode {
    if (design.direction.knownValue() != LayoutDirection.VERTICAL) return design
    if (compose.direction.knownValue() != LayoutDirection.STACK) return design
    val layers = filterVisualComposeNodes(compose.children)
    if (design.children.size < 2 || layers.size != design.children.size) return design
    val padding = design.padding.knownOrZero() ?: return design

    val children = design.children.mapIndexed { index, child ->
        val edges = PaddingEdge.entries.filter { edge ->
            when (edge) {
                PaddingEdge.TOP -> index == 0
                PaddingEdge.BOTTOM -> index == design.children.lastIndex
                PaddingEdge.START, PaddingEdge.END -> true
            }
        }
        val drawsNoEdge = (layers[index] as? ContainerNode)?.style?.paintsOwnEdge == false
        withOuterSpace(child, padding, edges, asPadding = drawsNoEdge) ?: return design
    }
    return design.copy(padding = IrValue.Absent, children = children)
}

/**
 * Adds the space of [outer] on [edges] to [child] and removes its layout weight.
 *
 * @param asPadding Whether the space is added to the child's padding instead of its margin.
 * @return The child, or `null` when it is no container or a distance could not be read.
 */
private fun withOuterSpace(
    child: LayoutNode,
    outer: PaddingValues,
    edges: List<PaddingEdge>,
    asPadding: Boolean
): ContainerNode? {
    if (child !is ContainerNode) return null
    val own = (if (asPadding) child.padding else child.margin).knownOrZero() ?: return null
    val combined = edges.fold(own) { space, edge ->
        val outerDp = outer.plainDp(edge) ?: return null
        val ownDp = own.plainDp(edge) ?: return null
        space.withEdge(edge, outerDp + ownDp)
    }
    val unweighted = child.copy(constraints = child.constraints.copy(weight = IrValue.Absent))
    return if (asPadding) unweighted.copy(padding = IrValue.Known(combined))
        else unweighted.copy(margin = IrValue.Known(combined))
}
