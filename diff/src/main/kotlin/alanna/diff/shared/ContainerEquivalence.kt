package alanna.diff.shared

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownValue
import kotlin.math.abs

/**
 * Returns `true` when one container is `STACK` (`Box`) and the other is `HORIZONTAL` or `VERTICAL`
 * (Figma Auto Layout has no stack mode), and both contain exactly one concrete visible child
 * (excluding residual `Spacer` leaves, `RepeatNode`, and `ChoiceNode`).
 *
 * @param figma Concrete Figma [ContainerNode].
 * @param compose Concrete Compose [ContainerNode].
 * @return `true` when the single-child direction difference reflects platform modeling rather than a layout error.
 */
internal fun isSingleChildStackEquivalent(
    figma: ContainerNode,
    compose: ContainerNode
): Boolean {
    val figmaDir = figma.direction.knownValue() ?: return false
    val composeDir = compose.direction.knownValue() ?: return false
    if ((figmaDir == LayoutDirection.STACK) == (composeDir == LayoutDirection.STACK)) return false
    if (figma.children.size > 1) return false

    val designHoldsOne = figma.children.size == 1
    val visualCompose = filterVisualComposeNodes(compose.children)
    if (visualCompose.isEmpty()) return !designHoldsOne && hasMatchingFixedSize(figma, compose)
    return when (val soleChild = visualCompose.singleOrNull()) {
        null, is RepeatNode -> false
        is ChoiceNode -> soleChild.branches.all { showsAtMostOneNode(it.nodes) } &&
            (designHoldsOne || soleChild.hasEmptyAlternative)
        else -> designHoldsOne || hasMatchingFixedSize(figma, compose)
    }
}

/**
 * Returns `true` when both containers draw their own edge and the design has one child, so the direction does not
 * decide where the child is placed. For example, a `Card { if (image == null) Icon(...); Image(...) }` is a column in
 * the code, while the design draws the same card as a row with one icon.
 *
 * The Compose container must be a surface with at most one child that is always shown and at most
 * [MAX_SURFACE_ALTERNATIVES] in total. A loop does not count, because it can draw several children. A painted button
 * around one icon on both sides, e.g. `FilledIconButton { Icon(...) }`, needs no surface.
 *
 * @param figma Design container.
 * @param compose Compose container.
 */
internal fun isPaintedSingleChildPair(figma: ContainerNode, compose: ContainerNode): Boolean {
    if (figma.children.size != 1) return false
    if (!figma.style.paintsOwnEdge || !compose.style.paintsOwnEdge) return false
    if (reachesSingleIconLeaf(figma) && reachesSingleIconLeaf(compose)) return true
    if (compose.role != ContainerRole.SURFACE) return false
    val children = filterVisualComposeNodes(compose.children)
    return children.size in 1..MAX_SURFACE_ALTERNATIVES &&
        children.none { it is RepeatNode } &&
        children.count { !it.mayBeHidden } <= 1
}

/** How many children a surface may have when only one of them is drawn at a time, e.g. a picture or its placeholder. */
private const val MAX_SURFACE_ALTERNATIVES: Int = 2

/** Returns `true` when a branch draws nothing or one concrete node, not a loop or another choice. */
private fun showsAtMostOneNode(branch: List<LayoutNode>): Boolean {
    val visual = filterVisualComposeNodes(branch)
    return visual.size <= 1 && visual.none { it is RepeatNode || it is ChoiceNode }
}

/**
 * Returns `true` when both containers have a known fixed width and height and they are equal on each axis,
 * e.g. a 30dp x 30dp checkbox box on both sides. The match is evidence that the two belong together.
 */
internal fun hasMatchingFixedSize(figma: ContainerNode, compose: ContainerNode): Boolean =
    LayoutAxis.entries.all { axis -> hasSameFixedSize(axis.sizingOf(figma), axis.sizingOf(compose)) }

/**
 * Compares two fixed sizes within [ValidationContext.DESIGN_ROUNDING_DP]; any other sizing is no evidence. The size
 * is used to recognise the layer, so `--tolerance` does not change it. A difference is still reported by the size rule.
 */
private fun hasSameFixedSize(figma: IrValue<SizingRule>, compose: IrValue<SizingRule>): Boolean {
    val designDp = figma.fixedDpOrNull() ?: return false
    val composeDp = compose.fixedDpOrNull() ?: return false
    return abs(designDp - composeDp) <= ValidationContext.DESIGN_ROUNDING_DP
}
