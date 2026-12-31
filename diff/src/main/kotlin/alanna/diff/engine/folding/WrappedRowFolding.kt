package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.isFullFill
import alanna.core.ir.knownValue

/**
 * Joins the rows of a design column into one wrapping row when the code draws them as one. A designer often places
 * the items in one frame per line, while the code has `FlowRow(maxItemsInEachRow = 2) { items.forEach { ... } }`.
 * The rows `[a, b]` and `[c, d]` become the row `[a, b, c, d]`, where the column's gap is the distance between lines.
 *
 * An item that shares its row equally gets that share as its width, e.g. half of a row with two items.
 *
 * The rows must draw nothing and hold equally many items, except the last one. When the code limits the number of
 * items per line, the design rows must have that number.
 *
 * @param design Design node that may hold the rows.
 * @param compose Compose node that [design] is compared with.
 * @param hints Design hints that tell which frames draw nothing.
 * @return The wrapping row, or [design] unchanged.
 */
internal fun joinWrappedRows(design: LayoutNode, compose: LayoutNode, hints: LayoutMatchHints): LayoutNode {
    if (design !is ContainerNode || compose !is ContainerNode) return design
    val flow = compose.flow ?: return design
    if (design.flow != null || compose.direction.knownValue() != LayoutDirection.HORIZONTAL) return design
    if (design.direction.knownValue() != LayoutDirection.VERTICAL || design.children.size < 2) return design
    val rows = design.children.map { it as? ContainerNode ?: return design }
    if (!isConsistentGridRowList(rows, LayoutDirection.HORIZONTAL, hints)) return design

    val itemsPerRow = rows.first().children.size
    val limit = flow.maxItemsPerLine.knownValue()
    if (limit != null && limit != itemsPerRow) return design
    return design.copy(
        direction = compose.direction,
        spacing = extractGridRowSpacing(rows),
        alignment = rows.first().alignment,
        children = rows.flatMap { it.children }.map { withRowShare(it, itemsPerRow) },
        flow = FlowLayout(lineSpacing = design.spacing)
    )
}

/** Returns [item] with its share of the row as width, when it shares the row equally with the other items. */
private fun withRowShare(item: LayoutNode, itemsPerRow: Int): LayoutNode {
    val sharesRow = item.constraints.weight != IrValue.Absent || item.constraints.horizontal.knownValue()?.isFullFill == true
    if (item !is ContainerNode || !sharesRow) return item
    val share = IrValue.Known(SizingRule.FILL(IrValue.Known(1f / itemsPerRow)))
    return item.copy(constraints = item.constraints.copy(weight = IrValue.Absent, horizontal = share))
}
