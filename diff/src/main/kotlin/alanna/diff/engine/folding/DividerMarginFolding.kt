package alanna.diff.engine.folding

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isDividerNode
import alanna.diff.shared.isPureDividerWrapper

/**
 * Moves the space that a divider pads around itself into the container it stands in, when the design draws the line
 * without a frame around it. In a column, `Text("A"); HorizontalDivider(Modifier.padding(vertical = 8.dp)); Text("B")`
 * becomes `[Text, line, Text]` with 8dp between them. Space before the first or after the last child becomes padding
 * of the container. Both are drawn in the same place as before.
 *
 * A divider after each item of a loop is handled in the same way. The number of items is then read from the design,
 * see [drawnChildren].
 *
 * Padding on the other axis, e.g. `padding(horizontal = 16.dp)` in a column, stays on the box around the divider and
 * is compared there, see [boxAroundLine]. The box is also kept when the design has a frame around its line, because
 * the two then match as they are.
 *
 * @param compose Compose container whose dividers are opened.
 * @param design Design container paired with [compose].
 * @return [compose] with the space moved, or [compose] unchanged.
 */
internal fun foldDividerMargins(compose: ContainerNode, design: ContainerNode): ContainerNode {
    val axis = LayoutAxis.of(compose.direction.knownValue()) ?: return compose
    if (compose.alignment.primary.knownValue()?.isDistributed == true) return compose
    val drawn = drawnChildren(compose, design.children.size) ?: return compose
    if (drawn.size < 2 || !hasUnframedLineForDividers(drawn, design)) return compose

    val drawsOptional = if (compose.children.any { it is RepeatNode }) true else drawsOptionalChildren(design, compose)
    val margins = drawn.map { readDividerMargin(it, axis, drawsOptional) ?: return compose }
    if (margins.all { it == ChildMargin.NONE }) return compose
    val gaps = declaredGaps(compose, drawn.size - 1) ?: return compose
    val padding = addOuterMargins(compose.padding, axis, margins.first().leadDp, margins.last().trailDp) ?: return compose
    return compose.copy(
        children = compose.children.map { child ->
            if (child is RepeatNode) child.copy(nodes = child.nodes.map { withoutDividerMargin(it, axis) }) else withoutDividerMargin(child, axis)
        },
        spacing = IrValue.Known(spacingFromGaps(addMargins(gaps, margins))),
        padding = padding
    )
}

/**
 * Puts a design [line] in an invisible box, so it can be compared with a [compose] divider that keeps a padded box of
 * its own, e.g. `HorizontalDivider(Modifier.padding(horizontal = 16.dp))`.
 *
 * A line that fills its parent has 0dp on both sides, so the padding in the code is reported as a difference. The
 * space beside a line of a fixed length, and the space across the line, belong to the design parent and are unknown.
 *
 * @return The box with [line] in it, or `null` when the two nodes are not a line and a padded divider.
 */
internal fun boxAroundLine(line: LayoutNode, compose: LayoutNode): ContainerNode? {
    if (!canBeLine(line) || compose !is ContainerNode || !isPaddedDivider(compose)) return null
    val divider = compose.children.single()
    val lengthAxis = LayoutAxis.entries.singleOrNull { it.sizingOf(divider).knownValue() is SizingRule.FILL } ?: return null
    val knownEdges = if (lengthAxis.sizingOf(line).knownValue() is SizingRule.FILL) lengthAxis.edges.toSet() else emptySet()
    val unknownEdges = (PaddingEdge.entries - knownEdges).associateWith {
        listOf(IrValue.Unknown("Space around the line belongs to its design parent"))
    }
    return ContainerNode(
        id = line.id,
        name = line.name,
        direction = compose.direction,
        padding = IrValue.Known(PaddingValues(contributions = unknownEdges)),
        children = listOf(line)
    )
}

/** Returns `true` for a design leaf that can be a drawn line: a line, or a plain shape. */
private fun canBeLine(node: LayoutNode): Boolean =
    node is LeafNode && (node.kind == LeafKind.DIVIDER || node.kind == LeafKind.GENERIC)

/**
 * Returns `true` for a divider in a box that only holds the padding from the divider's own modifier. Unlike
 * [isPureDividerWrapper], the box may not have a style, a role or a size of its own.
 */
private fun isPaddedDivider(node: LayoutNode): Boolean = node is ContainerNode && isPureDividerWrapper(node) &&
    node.role == null && !node.isOverlayOrScrollable && node.style.isUnset && node.constraints == SizingConstraints()

/**
 * Returns `true` when [drawn] has padded dividers, and the design has a line without a frame for them. With a layer for
 * each child, every padded divider must have its line at the same place. Otherwise one such line is enough.
 */
private fun hasUnframedLineForDividers(drawn: List<LayoutNode>, design: ContainerNode): Boolean {
    val dividers = drawn.indices.filter { isPaddedDivider(drawn[it]) }
    if (dividers.isEmpty()) return false
    // Without a layer for each child, the position does not tell which layer belongs to the divider.
    if (drawn.size != design.children.size) return design.children.any(::canBeLine)
    return dividers.all { canBeLine(design.children[it]) }
}

/**
 * Lists the children as they are drawn, with the only loop written out as many times as [designCount] has room for.
 * `Header(); items.forEach { Row(it); HorizontalDivider() }` against five layers gives header, row, divider, row,
 * divider. The last item may lack its divider.
 *
 * @return The children, or `null` when the items cannot be counted: there are several loops, a branch or an optional
 * sibling beside the loop, or the layers do not add up to whole items.
 */
private fun drawnChildren(compose: ContainerNode, designCount: Int): List<LayoutNode>? {
    val children = filterVisualComposeNodes(compose.children)
    if (children.none { it is RepeatNode }) return children
    val loop = children.singleOrNull { it is RepeatNode } as? RepeatNode ?: return null
    if ((children - loop + loop.nodes).any { it is ChoiceNode || it is RepeatNode }) return null
    if (children.any { it !== loop && it.isOptional } || loop.nodes.isEmpty()) return null

    val item = loop.nodes
    val loopCount = designCount - (children.size - 1)
    val lastLacksDivider = item.size > 1 && isDividerNode(item.last()) && loopCount % item.size == item.lastIndex
    if (loopCount < item.size || (loopCount % item.size != 0 && !lastLacksDivider)) return null
    val items = List(loopCount) { item[it % item.size] }
    return children.flatMap { if (it === loop) items else listOf(it) }
}

/** Reads the space a padded divider adds along [axis], [ChildMargin.NONE] for other nodes, or `null` when it is unknown. */
private fun readDividerMargin(node: LayoutNode, axis: LayoutAxis, drawsOptional: Boolean?): ChildMargin? {
    if (node !is ContainerNode || !isPaddedDivider(node)) return ChildMargin.NONE
    val padding = node.padding.knownOrZero() ?: return null
    val leadDp = padding.effectiveDp(axis.startEdge).knownValue() ?: return null
    val trailDp = padding.effectiveDp(axis.endEdge).knownValue() ?: return null
    return ChildMargin(leadDp, trailDp).whenDrawn(node, drawsOptional)
}

/** Takes the space along [axis] off a padded divider, and the box with it when no other padding is left. */
private fun withoutDividerMargin(node: LayoutNode, axis: LayoutAxis): LayoutNode {
    if (node !is ContainerNode || !isPaddedDivider(node)) return node
    val padding = node.padding.knownOrZero() ?: return node
    val sides = padding.copy(contributions = padding.contributions - axis.edges.toSet())
        .withEdge(axis.startEdge, 0f)
        .withEdge(axis.endEdge, 0f)
    return if (sides.isZero) node.children.single().withOptionalityOf(node) else node.copy(padding = IrValue.Known(sides))
}

/** Adds the space before the first and after the last child to [padding], or returns `null` when it cannot be added up. */
private fun addOuterMargins(
    padding: IrValue<PaddingValues>,
    axis: LayoutAxis,
    leadDp: Float?,
    trailDp: Float?
): IrValue<PaddingValues>? {
    if (leadDp == 0f && trailDp == 0f) return padding
    val known = padding.knownOrZero()
    val startDp = known?.plainDp(axis.startEdge)
    val endDp = known?.plainDp(axis.endEdge)
    if (startDp == null || endDp == null || leadDp == null || trailDp == null) return null
    return IrValue.Known(known.withEdge(axis.startEdge, startDp + leadDp).withEdge(axis.endEdge, endDp + trailDp))
}
