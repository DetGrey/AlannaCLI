package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.isFullFill
import alanna.core.ir.knownValue
import alanna.core.ir.toPrimary
import alanna.diff.shared.ValidationContext

/**
 * Returns `true` when a hugging Compose container places itself where a filling design container places its content.
 * For example, `Column { Row(Modifier.align(Alignment.End)) { ... } }` puts the row's children at the end of the
 * column, and so does a design row that fills the column and aligns its content at the end.
 *
 * Both containers must have the same direction, across the direction of their parent. A Compose container with a size
 * of its own is not covered, because its children can then lie elsewhere inside it.
 *
 * @param figma Design node.
 * @param compose Compose node.
 * @param context Context of the pair, with the direction of the parent.
 */
internal fun isPlacedByOwnAlignment(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Boolean {
    if (figma !is ContainerNode || compose !is ContainerNode || figma.direction != compose.direction) return false
    val axis = LayoutAxis.of(figma.direction.knownValue()) ?: return false
    if (LayoutAxis.of(context.parent.direction.knownValue()) != axis.opposite) return false
    if (axis.sizingOf(figma).knownValue()?.isFullFill != true) return false
    val composeHugs = axis.sizingOf(compose).let { it == IrValue.Absent || it.knownValue() == SizingRule.HUG }
    val place = compose.constraints.selfAlignment.knownValue()?.toPrimary()
    return composeHugs && place != null && place == figma.alignment.primary.knownValue()
}
