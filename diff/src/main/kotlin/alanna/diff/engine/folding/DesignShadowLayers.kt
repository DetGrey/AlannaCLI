package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode

/**
 * Excludes direct child layers confirmed to cast surface drop shadows from [container] during diffing,
 * while preserving the original Figma IR tree for `--dump-ir=figma`.
 *
 * @param container Figma container node being prepared for evaluation or alignment.
 * @param hints Layout match hints indexed by Figma layer ID.
 * @return [container] without confirmed `shadowLayerIds`, or [container] unchanged if none apply.
 */
internal fun stripDesignShadowLayers(
    container: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode {
    val shadowIds = hints.findDesignSection(container)?.shadowLayerIds
    if (shadowIds.isNullOrEmpty()) return container
    return container.copy(children = container.children.filterNot { it.id in shadowIds })
}

/**
 * Strips confirmed surface shadow layers from each direct [ContainerNode] child in [children]
 * so sibling matching and single-child topology checks observe true visible content counts.
 *
 * @param children Direct Figma children before sibling alignment.
 * @param hints Layout match hints indexed by Figma layer ID.
 * @return Child list with confirmed shadow layers excluded from direct container children.
 */
internal fun stripChildDesignShadowLayers(
    children: List<LayoutNode>,
    hints: LayoutMatchHints
): List<LayoutNode> {
    if (hints.designSections.isEmpty()) return children
    return children.map { child ->
        if (child is ContainerNode) stripDesignShadowLayers(child, hints) else child
    }
}
