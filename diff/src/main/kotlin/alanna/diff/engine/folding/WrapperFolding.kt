package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.markOptional
import alanna.diff.engine.pairing.drawsNothing

/** How many single-child design frames may lie around a text or a leaf, e.g. `Frame > Frame > Icon`. */
internal const val MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH: Int = 2

/** How many container layers may be folded into one on each side, e.g. `Card { Box { Column { ... } } }`. */
internal const val MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH: Int = 2

/**
 * A design node and a Compose node after the wrappers around both are folded.
 *
 * @property figma Design node, folded against [compose].
 * @property compose Compose node, folded against the original design node.
 */
internal data class CandidatePair(val figma: LayoutNode, val compose: LayoutNode)

/**
 * Folds the wrappers of two nodes that may belong together, so they can be scored or compared. The Compose
 * node is folded first, because the design node is then folded to fit the result.
 *
 * @param figma Design node.
 * @param compose Compose node.
 * @param matchHints Design section hints and marked navigation regions.
 * @param isBarSlot `true` when [compose] is a direct child of a top app bar or a marked navigation bar.
 * @return Both nodes after folding.
 */
internal fun prepareCandidatePair(
    figma: LayoutNode,
    compose: LayoutNode,
    matchHints: LayoutMatchHints,
    isBarSlot: Boolean = false
): CandidatePair {
    val foldedCompose = foldSingleChildComposeContainer(compose, figma, matchHints, isBarSlot)
    return CandidatePair(unwrapOrFoldFigmaWrapper(figma, foldedCompose, matchHints), foldedCompose)
}

/**
 * Returns this node as optional when the [wrapper] taken away around it is. In
 * `if (error != null) Box(Modifier.padding(top = 4.dp)) { Text(error) }` the condition is stored on the box,
 * so the text would otherwise be read as always shown.
 *
 * @param wrapper Compose container that is replaced by this node.
 * @return This node, or an optional copy of it.
 */
internal fun LayoutNode.withOptionalityOf(wrapper: ContainerNode): LayoutNode =
    if (wrapper.isOptional && !isOptional) markOptional() else this

/** Returns true when [node] is a container whose only child is a divider leaf. */
internal fun isPureDividerWrapper(node: LayoutNode): Boolean {
    val container = node as? ContainerNode ?: return false
    val sole = container.children.singleOrNull() as? LeafNode ?: return false
    return sole.kind == LeafKind.DIVIDER
}

/** Returns true when [node] is a divider leaf or a container wrapping only a divider leaf. */
internal fun isDividerNode(node: LayoutNode): Boolean =
    (node is LeafNode && node.kind == LeafKind.DIVIDER) || isPureDividerWrapper(node)

/**
 * Returns `true` when [container] adds no styling, clipping, overlay positioning, scrollability,
 * or non-zero edge padding, allowing it to participate in single-child container folding.
 *
 * @param container Figma container node inspected as a structural wrapper layer.
 * @param matchHints Layout match hints carrying `isUndecoratedFrame` metadata per Figma node ID.
 * @return `true` when [container] is purely structural and safe to fold.
 */
internal fun isNeutralInnerContainer(
    container: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (!isUnstyledStaticContainer(container, matchHints)) return false
    return container.padding.isAbsentOrZero()
}

/**
 * Returns `true` when [container] adds no visual styling, clipping, overlay positioning, or
 * scrollability — even if it carries edge padding (for example a Design Kit `State-layer` or
 * `Content` frame inside a styled component).
 */
internal fun isUnstyledStaticContainer(
    container: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean = !container.isOverlayOrScrollable && isUnstyledContainer(container, matchHints)

/**
 * Follows the only child of each container, e.g. `Frame > Frame > Icon` gives both frames and the icon.
 * The sequence starts with [node] and ends at the first node that is no container or does not have one child.
 */
internal fun singleChildChain(node: LayoutNode): Sequence<LayoutNode> =
    generateSequence(node) { (it as? ContainerNode)?.children?.singleOrNull() }

/**
 * Returns `true` when Figma's own metadata says that [container] has no styling. Unlike [isUnstyledContainer], a
 * container without metadata does not count, so this is used where a wrong guess would open a real section.
 */
internal fun isConfirmedUndecorated(container: ContainerNode, matchHints: LayoutMatchHints): Boolean =
    matchHints.findDesignSection(container)?.isUndecoratedFrame == true

/**
 * Returns `true` when [container] has no styling of its own. Figma's own metadata decides when there is any.
 * Otherwise no style may be set, see [StyleProperties.isUnset].
 *
 * This is stricter than [drawsNothing], which allows clipping, and than the check in the sizing rule, which
 * only looks for a visible background, border or rounded corners.
 */
internal fun isUnstyledContainer(container: ContainerNode, matchHints: LayoutMatchHints): Boolean =
    matchHints.findDesignSection(container)?.isUndecoratedFrame ?: container.style.isUnset
