package alanna.diff.shared

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.isFullFill
import alanna.core.ir.isSpacer
import alanna.core.ir.knownValue

/** `true` for a plain layout container that does not wrap into lines, such as a column, row or box. */
internal val ContainerNode.isPlainLayout: Boolean
    get() = role == ContainerRole.LAYOUT && flow == null

/** `true` for a plain layout container that stacks its children on top of each other, such as a box. */
internal val ContainerNode.isPlainStack: Boolean
    get() = isPlainLayout && direction.knownValue() == LayoutDirection.STACK

/**
 * Filters out non-visual residual `Spacer` leaves from [composeChildren] before sibling matching.
 */
internal fun filterVisualComposeNodes(composeChildren: List<LayoutNode>): List<LayoutNode> =
    composeChildren.filterNot { it.isSpacer }

/** `true` for a child that is not always shown, e.g. `if (error != null) Text(error)` or a `when` with an empty branch. */
internal val LayoutNode.mayBeHidden: Boolean
    get() = isOptional || (this is ChoiceNode && hasEmptyAlternative)

/**
 * Returns the single content child of a stacking [container] whose other children are background
 * layers drawn behind it, e.g. the `Column` in
 * `Box { Image(Modifier.fillMaxSize()); Column(Modifier.padding(16.dp)) { ... } }`.
 * The background layers must come first, because a `Box` draws its children in order.
 *
 * @param container Compose container to look into.
 * @return The content child, or `null` when [container] does not stack its children or has no
 *   background layer followed by exactly one other child.
 */
internal fun contentAboveBackdrop(container: ContainerNode): LayoutNode? {
    if (container.direction.knownValue() != LayoutDirection.STACK) return null
    val visual = filterVisualComposeNodes(container.children)
    val firstContent = visual.indexOfFirst { !isBackdropLayer(it) }
    if (firstContent <= 0) return null
    return visual.drop(firstContent).singleOrNull()
}

/**
 * Returns `true` for a background layer: an image, `Canvas` or other drawn leaf that fills its parent
 * on both axes, such as `Image(Modifier.fillMaxSize())` or `Canvas(Modifier.matchParentSize())`.
 * A condition that only shows such a layer, like `if (bitmap != null) Image(...)`, also counts.
 */
internal fun isBackdropLayer(node: LayoutNode): Boolean = when (node) {
    is LeafNode -> node.kind in BACKDROP_LEAF_KINDS && fillsParent(node)
    is ChoiceNode -> node.branches.any { it.nodes.isNotEmpty() } &&
        node.branches.all { branch -> branch.nodes.isEmpty() || branch.nodes.singleOrNull()?.let(::isBackdropLayer) == true }
    else -> false
}

private fun fillsParent(node: LayoutNode): Boolean =
    LayoutAxis.entries.all { it.sizingOf(node).knownValue()?.isFullFill == true }

/**
 * `true` when this style draws nothing of its own. Clipping alone counts as nothing drawn, e.g. the
 * `Modifier.clipToBounds()` of a screen viewport, because it only cuts off what the children draw.
 */
internal val StyleProperties.drawsNothing: Boolean
    get() = copy(clipsContent = false).isUnset

/**
 * `true` when this style shows where the node ends, with a background or a border. Padding inside such a node is
 * seen as part of the node, and padding inside any other node only looks like empty space around its content.
 */
internal val StyleProperties.paintsOwnEdge: Boolean
    get() = background != IrValue.Absent || border != IrValue.Absent

/** Leaf kinds that can draw a background layer. */
private val BACKDROP_LEAF_KINDS: Set<LeafKind> = setOf(LeafKind.IMAGE, LeafKind.GENERIC)
