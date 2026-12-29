package alanna.diff.shared

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode

/** How many single-child design frames may lie around a text or generic leaf. */
internal const val MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH: Int = 2

/** How many single-child design frames may lie around an icon leaf, including touch-target wrappers. */
internal const val MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH: Int = 3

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
 * Follows the only child of each container, e.g. `Frame > Frame > Icon` gives both frames and the icon.
 * The sequence starts with [node] and ends at the first node that is no container or does not have one child.
 */
internal fun singleChildChain(node: LayoutNode): Sequence<LayoutNode> =
    generateSequence(node) { (it as? ContainerNode)?.children?.singleOrNull() }

/**
 * Walks up to [MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH] single-child hops inside [container] and
 * returns `true` when the innermost child is a [LeafNode] with [LeafKind.ICON].
 */
internal fun reachesSingleIconLeaf(container: ContainerNode): Boolean {
    val innermost = singleChildChain(container).take(MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH + 1).last()
    return innermost is LeafNode && innermost.kind == LeafKind.ICON
}
