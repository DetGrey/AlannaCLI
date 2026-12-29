package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue

/** A single-child margin frame: [start]/[end] main-axis margins around [inner]. */
internal class MarginWrapper(val start: Float, val end: Float, val inner: LayoutNode)

/** Finds an undecorated single-child frame with positive padding on one main-axis edge. */
internal fun findFigmaMarginWrapper(
    node: LayoutNode,
    axis: LayoutAxis,
    matchHints: LayoutMatchHints
): MarginWrapper? {
    if (node !is ContainerNode || node.children.size != 1 || node.isOverlayOrScrollable) return null
    if (!isUnstyledContainer(node, matchHints)) return null
    val padding = node.padding.knownValue() ?: return null
    if (!padding.isZeroOn(axis.opposite)) return null
    val start = padding.effectiveDp(axis.startEdge).knownValue() ?: return null
    val end = padding.effectiveDp(axis.endEdge).knownValue() ?: return null
    if (start < 0f || end < 0f || (start == 0f) == (end == 0f)) return null
    return MarginWrapper(start, end, node.children.single())
}
