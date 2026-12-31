package alanna.diff.shared

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.LayoutDirection
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue

/** Fewest texts in the column of a filled text field: the label and the value. */
private const val MIN_FILLED_FIELD_TEXTS: Int = 2

/** How many frames inside a design field are searched for the column of texts. */
private const val MAX_TEXT_COLUMN_DEPTH: Int = 3

/**
 * Returns the design column with the label and the value of a filled text field: [design] itself, or a column inside
 * it, e.g. `Body` in `[Icon, Body[Label, Value], Icon]`. A frame around a single text counts as that text.
 *
 * @param design Design container that stands for a text field.
 * @return The column, or `null` when the design has no two texts below each other, as in an empty field.
 */
internal fun filledFieldTextColumn(design: ContainerNode): ContainerNode? = findTextColumn(design, MAX_TEXT_COLUMN_DEPTH)

private fun findTextColumn(node: ContainerNode, remainingDepth: Int): ContainerNode? {
    val isTextColumn = node.direction.knownValue() == LayoutDirection.VERTICAL &&
        node.children.size >= MIN_FILLED_FIELD_TEXTS &&
        node.children.all { soleContentOf(it) is TextNode }
    if (isTextColumn) return node
    if (remainingDepth == 0) return null
    return node.children.filterIsInstance<ContainerNode>().firstNotNullOfOrNull { findTextColumn(it, remainingDepth - 1) }
}

/** Returns `true` when every branch is one text field, so the first branch is the filled field. */
internal fun isTextFieldChoice(choice: ChoiceNode): Boolean = choice.branches.isNotEmpty() && choice.branches.all { branch ->
    (branch.nodes.singleOrNull() as? ContainerNode)?.role == ContainerRole.TEXT_FIELD
}
