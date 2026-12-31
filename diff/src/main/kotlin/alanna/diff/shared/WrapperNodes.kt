package alanna.diff.shared

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues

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

/**
 * Returns `true` when [padding] holds no value that can be compared: there is no padding, or every part of it is
 * unread, e.g. `Modifier.padding(innerPadding)` where a scaffold decides the padding at runtime. Padding with a known
 * part, such as `Modifier.padding(innerPadding).padding(16.dp)`, gives `false`.
 */
internal fun hasNoKnownPadding(padding: IrValue<PaddingValues>): Boolean = when (padding) {
    is IrValue.Known -> PaddingEdge.entries.all { edge ->
        padding.value.baseLiteralDp(edge) == 0f && padding.value.contributions[edge].orEmpty().none { it is IrValue.Known }
    }
    is IrValue.Unknown, IrValue.Absent -> true
}

/** Highest number of one-child containers passed when looking for a wrapped node. */
private const val MAX_SOLE_CONTENT_DEPTH: Int = 3

/**
 * Returns the node inside a chain of one-child containers, e.g. the divider in
 * `Box(Modifier.padding(start = 20.dp)) { HorizontalDivider() }`, or [node] itself.
 */
internal fun soleContentOf(node: LayoutNode): LayoutNode =
    singleChildChain(node).take(MAX_SOLE_CONTENT_DEPTH + 1).last()
