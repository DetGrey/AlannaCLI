package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.diff.engine.folding.isNeutralInnerContainer

/**
 * Opens the design groups that only hold their layers together, when the code may have the content directly in the
 * parent. Such a group has no Auto Layout and draws nothing, e.g. `Group 1 > [Picture, Title]` against
 * `Box { Image(); Text() }`.
 *
 * @param figma Design siblings in a frame without Auto Layout.
 * @param compose Compose siblings. A loop or a condition among them can stand for a whole group, so nothing is opened.
 * @param hints Design hints that tell which frames draw nothing.
 * @return The design siblings with the groups replaced by their children, or `null` when nothing can be opened.
 */
internal fun openFreeGroups(figma: List<LayoutNode>, compose: List<LayoutNode>, hints: LayoutMatchHints): List<LayoutNode>? {
    if (compose.size <= figma.size || compose.any { it is RepeatNode || it is ChoiceNode }) return null
    // A frame that draws something or has Auto Layout is a layer of its own, so the siblings are not all loose.
    if (figma.any { it is ContainerNode && !isFreeGroup(it, hints) }) return null
    val opened = figma.flatMap { if (it is ContainerNode) it.children else listOf(it) }
    return opened.takeIf { it.size > figma.size && hints.findDesignBounds(it.first()) != null }
}

/** Returns `true` when [node] has several layers, no Auto Layout, draws nothing and is not named as a navigation bar. */
private fun isFreeGroup(node: ContainerNode, hints: LayoutMatchHints): Boolean =
    node.children.size >= 2 && node.direction is IrValue.Unknown &&
        NavigationRegion.fromLabel(node.name) == null && isNeutralInnerContainer(node, hints)
