package alanna.diff.engine.preparation

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownValue
import alanna.diff.shared.filledFieldTextColumn

private const val TEXT_COLUMN_HEIGHT_REASON = "The height of the label and value is managed by the text field"

/**
 * Arranges the texts of a filled Compose text field as the design does, so that label and value are compared with
 * label and value. Material 3 places them itself, and the code does not say how. Two cases are changed:
 * 1. **The design has icons around the texts:** `[Label, Value]` against `[Icon, Body[Label, Value], Icon]` becomes
 *    `[Column[Label, Value]]`, so that the icons are what is missing.
 * 2. **The code only has a value:** `Value` against the column `[Label, Value]` becomes a column, and the text
 *    is named after the design's value, so that the label is what is missing.
 *
 * @param figma Design container.
 * @param compose Compose container it is compared with.
 * @return [compose] in the arrangement of the design, or [compose] unchanged when neither case applies.
 */
internal fun fitFilledTextField(figma: ContainerNode, compose: ContainerNode): ContainerNode {
    if (compose.role != ContainerRole.TEXT_FIELD) return compose
    val designColumn = filledFieldTextColumn(figma) ?: return compose
    return when {
        designColumn !== figma -> withTextsInColumn(figma, compose)
        else -> withValueInColumn(designColumn, compose)
    }
}

/** Case 1 of [fitFilledTextField]: moves the texts of a column into a column of their own inside a row. */
private fun withTextsInColumn(figma: ContainerNode, compose: ContainerNode): ContainerNode {
    val isColumnAgainstRow = compose.direction.knownValue() == LayoutDirection.VERTICAL &&
        figma.direction.knownValue() == LayoutDirection.HORIZONTAL
    if (!isColumnAgainstRow || compose.children.size < 2) return compose
    val texts = ContainerNode(
        direction = compose.direction,
        spacing = compose.spacing,
        alignment = compose.alignment,
        children = compose.children,
        sourceLocation = compose.sourceLocation,
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FILL()),
            vertical = IrValue.Unknown(TEXT_COLUMN_HEIGHT_REASON)
        )
    )
    return compose.copy(
        direction = figma.direction,
        alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.CENTER)),
        children = listOf(texts)
    )
}

/** Case 2 of [fitFilledTextField]: a single value takes the place of the last text in the design's column. */
private fun withValueInColumn(designColumn: ContainerNode, compose: ContainerNode): ContainerNode {
    val value = compose.children.singleOrNull() as? TextNode ?: return compose
    // A written text is a placeholder or a label, not the value.
    if (value.textSourceKind != TextSourceKind.EXPRESSION) return compose
    return compose.copy(
        direction = designColumn.direction,
        alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.START)),
        children = listOf(value.copy(name = designColumn.children.last().name))
    )
}
