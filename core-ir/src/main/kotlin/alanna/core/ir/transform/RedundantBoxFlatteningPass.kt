package alanna.core.ir.transform

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode

/**
 * Immutable Parr Pattern 15 Tree Rewriter that flattens redundant wrapper containers
 * (UI Design Smells / Yang & Li, 2024 / FR-13 / A.21 Rule 2).
 *
 * Traverses the layout tree post-order (bottom-up):
 * 1. Recursively flattens children of containers and branches of choice nodes.
 * 2. Prunes a [ContainerNode] if it represents a redundant `Box`:
 *    - Has [LayoutDirection.STACK] (Box in Jetpack Compose).
 *    - Has exactly 1 child (`children.size == 1`).
 *    - Has default unstyled [StyleProperties] (no background, border, cornerRadius, elevation 0).
 *    - Has default [PaddingValues] (all edge insets are 0 dp).
 *    - Has no explicit sizing constraints or weight.
 *    - Has default [Alignment] or neither axis applies, as on a Figma stack without Auto Layout.
 *    - Has not been marked as optional (`isOptional == false`).
 *    - Has no synthetic spacing or padding locations.
 * 3. When a redundant box is pruned, its [SourceLocation] is reported to [onRedundantBox]
 *    for non-blocking diagnostic reporting (FR-13), and its single child replaces it in the hierarchy.
 */
fun LayoutNode.flattenRedundantBoxes(
    onRedundantBox: (SourceLocation) -> Unit = {}
): LayoutNode = when (this) {
    is ContainerNode -> flattenContainer(onRedundantBox)
    is TextNode -> this
    is LeafNode -> this
    is ChoiceNode -> copy(branches = branches.map { branch ->
        branch.copy(nodes = branch.nodes.map { it.flattenRedundantBoxes(onRedundantBox) })
    })
    is RepeatNode -> copy(nodes = nodes.map { it.flattenRedundantBoxes(onRedundantBox) })
}

/**
 * Flattens the children first, then replaces a redundant stack with its single child.
 */
private fun ContainerNode.flattenContainer(
    onRedundantBox: (SourceLocation) -> Unit
): LayoutNode {
    // 1. Recursively flatten all child subtrees bottom-up
    val flattenedChildren = children.map { it.flattenRedundantBoxes(onRedundantBox) }

    // 2. Check if this container is a redundant Box wrapper
    if (isRedundantBox(flattenedChildren)) {
        sourceLocation?.let { onRedundantBox(it) }
        return flattenedChildren.single()
    }

    return copy(children = flattenedChildren)
}

/**
 * Determines whether this container is a redundant Box wrapper that adds no visual
 * or geometrical constraints (Yang & Li, 2024 / FR-13 / A.21 Rule 2).
 */
private fun ContainerNode.isRedundantBox(flattenedChildren: List<LayoutNode>): Boolean {
    if (direction != IrValue.Known(LayoutDirection.STACK)) return false
    if (flattenedChildren.size != 1) return false
    if (isOptional) return false
    if (isScrollable) return false
    if (style != StyleProperties()) return false
    if (padding != IrValue.Known(PaddingValues()) && padding != IrValue.Absent) return false
    if (constraints.horizontal != IrValue.Absent || constraints.vertical != IrValue.Absent) return false
    if (constraints.weight != IrValue.Absent) return false
    if (alignment != Alignment() && alignment != Alignment(IrValue.Absent, IrValue.Absent)) return false
    if (spacingLocations.isNotEmpty() || paddingLocations.isNotEmpty()) return false
    return true
}
