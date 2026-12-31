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

/** Returns `true` for a frame that draws nothing and only pads the sides across [axis] of at least two children. */
private fun isInsetGroup(node: LayoutNode, axis: LayoutAxis, hints: LayoutMatchHints): Boolean {
    val group = node as? ContainerNode ?: return false
    if (group.children.size < 2 || !axis.isPrimaryIn(group.direction)) return false
    if (group.isOverlayOrScrollable || !isConfirmedUndecorated(group, hints)) return false
    val padding = group.padding.knownValue() ?: return false
    return !padding.isZero && axis.edges.all { padding.plainDp(it) == 0f }
}

/** Returns `true` for a node such as `Text(name, Modifier.padding(start = 4.dp))`, which is read as a box around the text. */
private fun isInvisibleBoxWithPadding(node: LayoutNode): Boolean =
    node is ContainerNode && !node.style.paintsOwnEdge && !node.padding.isAbsentOrZero()

/** Puts [content] in a box with [padding], the same form as a padded element in the code. */
private fun withInset(content: LayoutNode, padding: IrValue<PaddingValues>): LayoutNode = ContainerNode(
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
