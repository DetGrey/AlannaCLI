package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.isNeutralInnerContainer

/** Fewest layers that are read as the cells of a nested loop. Fewer can be a coincidence. */
private const val MIN_GRID_CELLS: Int = 4

/**
 * Returns `true` when [layer] only groups several layers from top to bottom and draws nothing itself. The code may
 * then have the content of the group as siblings without a container around them.
 *
 * @param layer Design layer in a frame without Auto Layout.
 * @param hints Design hints that tell which frames draw nothing.
 */
internal fun isPlainColumnGroup(layer: LayoutNode, hints: LayoutMatchHints): Boolean =
    layer is ContainerNode && layer.children.size >= 2 && NavigationRegion.fromLabel(layer.name) == null &&
        layer.direction.knownValue() == LayoutDirection.VERTICAL && isNeutralInnerContainer(layer, hints)

/**
 * Finds the Compose siblings that a design group holds. For example, the design has `Column > [Picture, Rows]` and the
 * code writes `Picture(); Rows()` between other elements of a `ConstraintLayout`.
 *
 * Each layer in the group must be of the same kind as the sibling at the same place. There must be only one such place,
 * because it is otherwise not known which siblings the group belongs to.
 *
 * @param group Design group, see [isPlainColumnGroup].
 * @param siblings Compose siblings in source order. A sibling that is optional or has a partner is `null`.
 * @param structure Compares the kind of a layer and a Compose node.
 * @return Index in [siblings] of the first sibling in the group, or `null` when there is no single match.
 */
internal fun findGroupStart(
    group: ContainerNode,
    siblings: List<LayoutNode?>,
    structure: StructuralContainerPairing
): Int? = (0..siblings.size - group.children.size).singleOrNull { start ->
    group.children.withIndex().all { (offset, layer) ->
        val sibling = siblings[start + offset]
        sibling != null && (structure.isSameKind(layer, sibling) || mayHoldLoopItems(layer, sibling))
    }
}

/** Returns `true` when both nodes hold several elements, and [node] makes them with a loop. */
private fun mayHoldLoopItems(layer: LayoutNode, node: LayoutNode): Boolean =
    layer is ContainerNode && layer.children.size >= 2 && node is ContainerNode && node.children.any { it is RepeatNode }

/**
 * Finds the cells of a loop inside a loop, when the code places every cell by its position. For example,
 * `rows.forEach { row -> row.cells.forEach { Cell(Modifier.offset(...)) } }` in a `Box` has no container for a row, but
 * the design may have a frame for each row or for a block of rows. The frames are opened, and the cells are compared
 * one by one with the inner loop.
 *
 * All cells must be alike and of the same kind as the element the inner loop draws. A frame with a text is not
 * opened, because it is then a section and not a row of cells.
 *
 * @param loop Outer loop.
 * @param layers Design layers without a partner.
 * @param structure Compares the kind of a layer and a Compose node.
 * @return The cells from first to last, or `null` when the layers are no such cells.
 */
internal fun findNestedLoopCells(
    loop: RepeatNode,
    layers: List<LayoutNode>,
    structure: StructuralContainerPairing
): List<LayoutNode>? {
    val cell = (loop.nodes.singleOrNull() as? RepeatNode)?.nodes?.singleOrNull() ?: return null
    val cells = layers.flatMap(::openRows)
    val areAlike = cells.distinctBy { it::class }.size == 1 && cells.all { structure.isSameKind(it, cell) }
    return cells.takeIf { it.size >= MIN_GRID_CELLS && areAlike }
}

/** Returns the layers inside [layer] when it is a frame around several layers without texts, or [layer] itself. */
private fun openRows(layer: LayoutNode): List<LayoutNode> {
    val children = (layer as? ContainerNode)?.children.orEmpty()
    val isRow = children.size >= 2 && children.none { it is TextNode }
    return if (isRow) children.flatMap(::openRows) else listOf(layer)
}
