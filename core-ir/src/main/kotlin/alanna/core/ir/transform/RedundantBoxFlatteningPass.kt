package alanna.core.ir.transform

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode

/**
 * Immutable Parr Pattern 15 Tree Rewriter that flattens redundant wrapper containers
 * (UI Design Smells / Yang & Li, 2024 / FR-13 / A.21 Rule 2).
 *
 * Traverses the layout tree post-order (bottom-up):
 * 1. Recursively flattens children of containers, branches of choice nodes, and templates of repeat nodes.
 * 2. Prunes a [ContainerNode] if it represents a redundant `Box`:
 *    - Has [LayoutDirection.STACK] (Box in Jetpack Compose).
 *    - Has exactly 1 child (`children.size == 1`).
 *    - Has default unstyled [StyleProperties] (no background, border, cornerRadius, elevation 0).
 *    - Has default [PaddingValues] (all edge insets are 0 dp).
 *    - Has no explicit sizing constraints, weight, or coordinate offset.
 *    - Has default [Alignment] or neither axis applies, as on a Figma stack without Auto Layout.
 *    - Has not been marked as optional (`isOptional == false`).
 *    - Has no synthetic spacing or padding locations.
 * 3. When a redundant box with a source location is pruned, a [PreDiffWarning.RedundantBoxWrapper]
 *    is recorded in the returned [IrPassResult] for non-blocking diagnostic reporting (FR-13),
 *    and its single child replaces it in the hierarchy.
 *
 * @return An [IrPassResult] containing the flattened [LayoutNode] and collected warnings in post-order.
 */
fun LayoutNode.flattenRedundantBoxes(): IrPassResult {
    val warnings = mutableListOf<PreDiffWarning>()
    val flattened = flattenNode(warnings)
    return IrPassResult(node = flattened, warnings = warnings)
}

/**
 * Recursively flattens this node and records any pruned redundant wrapper boxes into [warnings].
 */
private fun LayoutNode.flattenNode(warnings: MutableList<PreDiffWarning>): LayoutNode = when (this) {
    is ContainerNode -> flattenContainer(warnings)
    is TextNode -> this
    is LeafNode -> this
    is ChoiceNode -> copy(branches = branches.map { branch ->
        branch.copy(nodes = branch.nodes.map { it.flattenNode(warnings) })
    })
    is RepeatNode -> copy(nodes = nodes.map { it.flattenNode(warnings) })
}

/**
 * Flattens the children first, then replaces a redundant stack with its single child.
 */
private fun ContainerNode.flattenContainer(
    warnings: MutableList<PreDiffWarning>
): LayoutNode {
    // 1. Recursively flatten all child subtrees bottom-up
    val flattenedChildren = children.map { it.flattenNode(warnings) }

    // 2. Check if this container is a redundant Box wrapper
    if (isRedundantBox(flattenedChildren)) {
        val location = sourceLocation
        if (location != null) {
            warnings.add(PreDiffWarning.RedundantBoxWrapper(location))
        }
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
    if (constraints.offset != IrValue.Absent) return false
    if (constraints.hasSelfAlignment) return false
    if (alignment != Alignment() && alignment != Alignment.ABSENT) return false
    if (spacingLocations.isNotEmpty() || paddingLocations.isNotEmpty()) return false
    return true
}
