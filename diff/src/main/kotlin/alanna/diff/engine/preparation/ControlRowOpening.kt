package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.SizingRule
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.engine.scoring.countSharedKnownTexts
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isPlainLayout

/**
 * Opens a plain `Row` in a `Row` when one of its children is a control that the design has directly in the outer
 * row, e.g. a text field in `Row { Row { Icon(); TextField() }; Button() }`. A control is a design container that
 * stacks its content vertically, such as a label above a value.
 *
 * The control is then paired with the design's control, and other children of the inner row are paired or reported
 * on their own. Without this, the inner row itself would be compared with the design's control.
 *
 * @param compose Compose container after wrapper folding.
 * @param figma Design container it is compared with.
 * @param hints Compose hints that mark the navigation bars.
 * @return [compose] with the rows opened, or [compose] unchanged.
 */
internal fun openRowsAroundControls(compose: ContainerNode, figma: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    if (listOf(compose, figma).any { it.direction.knownValue() != LayoutDirection.HORIZONTAL }) return compose
    val stackedControls = figma.children.filterIsInstance<ContainerNode>()
        .filter { it.direction.knownValue() == LayoutDirection.VERTICAL }
    var isOpened = false
    val children = compose.children.flatMap { child ->
        val opened = (child as? ContainerNode)?.takeIf { isPlainRow(it, hints) }?.let { row ->
            stackedControls.firstNotNullOfOrNull { design -> openRowAround(design, row) }
        }
        if (opened != null) isOpened = true
        opened ?: listOf(child)
    }
    return if (isOpened) compose.copy(children = children) else compose
}

/** Returns `true` when [row] only puts its children beside each other. It may have a width. */
private fun isPlainRow(row: ContainerNode, hints: LayoutMatchHints): Boolean {
    if (row.direction.knownValue() != LayoutDirection.HORIZONTAL || !row.isPlainLayout) return false
    if (row.isOptional || row.isOverlayOrScrollable || row.hasUnreadModifier) return false
    return row.style.isUnset && row.padding.isAbsentOrZero() && row.margin.isAbsentOrZero() &&
        hints.compose.navigationRegion(row) == null
}

/**
 * Returns the children of [row] when exactly one of them is the control [design], known by a shared text and the
 * vertical direction. A condition, such as a text field with and without a value, is replaced by the control.
 * A control that fills the row takes over the row's width.
 *
 * @return The children, or `null` when none or several of them can be the control.
 */
private fun openRowAround(design: ContainerNode, row: ContainerNode): List<LayoutNode>? {
    val children = filterVisualComposeNodes(row.children)
    val (index, control) = children.withIndex().mapNotNull { (index, child) ->
        shownContainers(child)
            .firstOrNull { it.direction == design.direction && countSharedKnownTexts(design, it) > 0 }
            ?.let { index to it }
    }.singleOrNull() ?: return null
    val sized = if (control.constraints.horizontal.knownValue() is SizingRule.FILL) {
        control.copy(
            constraints = control.constraints.copy(
                horizontal = row.constraints.horizontal,
                weight = row.constraints.weight
            )
        )
    } else {
        control
    }
    return children.mapIndexed { position, child -> if (position == index) sized else child }
}

/** Returns [node] itself when it is a container, or the containers a condition can show. */
private fun shownContainers(node: LayoutNode): List<ContainerNode> = when (node) {
    is ContainerNode -> listOf(node)
    is ChoiceNode -> node.branches.flatMap { it.nodes }.flatMap(::shownContainers)
    else -> emptyList()
}
