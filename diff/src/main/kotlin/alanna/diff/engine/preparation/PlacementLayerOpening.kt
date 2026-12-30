package alanna.diff.engine.preparation

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isFullFill
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.core.ir.markOptional
import alanna.core.ir.mergeWith
import alanna.diff.shared.drawsNothing
import alanna.diff.shared.isPlainLayout

/**
 * Opens invisible Compose layers that cover the screen only to place their content at the bottom, e.g. a bar:
 *
 * ```kotlin
 * Box(Modifier.padding(8.dp).fillMaxSize(), contentAlignment = Alignment.BottomCenter) { AddBar() }
 * ```
 *
 * The design has only the bar, placed freely on the screen, so the bar takes the place of the layer among its
 * siblings. The layer's padding becomes the bar's margin, so the bar's width is still compared with the space
 * that is left. The distance to the bottom of the screen is not compared.
 * Layers inside the branches of a condition are opened too.
 *
 * @param compose Compose container whose children may be placement layers.
 * @param figma Design container it is compared with. Without a freely placed child nothing is opened.
 * @param hints Compose hints that mark the navigation bars.
 * @return [compose] with the layers replaced by their content, or [compose] unchanged.
 */
internal fun openPlacementLayers(compose: ContainerNode, figma: ContainerNode, hints: LayoutMatchHints): ContainerNode {
    if (figma.children.none { it.isOverlay }) return compose
    val opened = openLayersIn(compose.children, hints)
    return if (opened === compose.children) compose else compose.copy(children = opened)
}

/** Replaces each placement layer in [nodes] with its content, or returns [nodes] itself when there is none. */
private fun openLayersIn(nodes: List<LayoutNode>, hints: LayoutMatchHints): List<LayoutNode> {
    val opened = nodes.flatMap { node ->
        when {
            node is ContainerNode && isPlacementLayer(node, hints) -> contentOf(node, hints)
            node is ChoiceNode -> listOf(openLayersInBranches(node, hints))
            else -> listOf(node)
        }
    }
    val isUnchanged = opened.size == nodes.size && opened.indices.all { opened[it] === nodes[it] }
    return if (isUnchanged) nodes else opened
}

/** Opens the placement layers in each branch of [choice], or returns [choice] itself when there is none. */
private fun openLayersInBranches(choice: ChoiceNode, hints: LayoutMatchHints): ChoiceNode {
    val branches = choice.branches.map { branch ->
        val nodes = openLayersIn(branch.nodes, hints)
        if (nodes === branch.nodes) branch else branch.copy(nodes = nodes)
    }
    val isUnchanged = branches.indices.all { branches[it] === choice.branches[it] }
    return if (isUnchanged) choice else choice.copy(branches = branches)
}

/** Returns `true` when [node] fills both axes, draws nothing and places its content at the bottom. */
private fun isPlacementLayer(node: ContainerNode, hints: LayoutMatchHints): Boolean {
    if (!node.isPlainLayout || node.isOverlayOrScrollable || node.hasUnreadModifier) return false
    if (!node.style.drawsNothing || hints.compose.navigationRegion(node) != null) return false
    val constraints = node.constraints
    if (constraints.weight != IrValue.Absent || constraints.offset != IrValue.Absent) return false
    val fillsScreen = constraints.horizontal.knownValue()?.isFullFill == true &&
        constraints.vertical.knownValue()?.isFullFill == true
    // Both a `Box` and a `Column` keep their vertical placement in the primary alignment.
    val placesVertically = node.direction.knownValue().let { it == LayoutDirection.STACK || it == LayoutDirection.VERTICAL }
    return fillsScreen && placesVertically && node.alignment.primary.knownValue() == PrimaryAlignment.END
}

/** Returns the content of [layer] with the layer's padding as margin. Content of an optional layer is optional. */
private fun contentOf(layer: ContainerNode, hints: LayoutMatchHints): List<LayoutNode> =
    openLayersIn(layer.children, hints).map { child ->
        val placed = withMargin(child, layer.padding, hints)
        if (layer.isOptional) placed.markOptional() else placed
    }

/** Adds [margin] to a container, or to each container a condition can show. Texts and icons have no margin. */
private fun withMargin(node: LayoutNode, margin: IrValue<PaddingValues>, hints: LayoutMatchHints): LayoutNode = when {
    // The hints know a navigation bar by identity, so it must not be copied.
    margin.isAbsentOrZero() || hints.compose.navigationRegion(node) != null -> node
    node is ContainerNode -> node.copy(margin = margin.mergeWith(node.margin, "Margin is unknown"))
    node is ChoiceNode -> node.copy(
        branches = node.branches.map { branch -> branch.copy(nodes = branch.nodes.map { withMargin(it, margin, hints) }) }
    )
    else -> node
}
