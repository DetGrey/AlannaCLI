package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.TextNode
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.pairing.SiblingMarginAlignment
import alanna.diff.engine.pairing.filterVisualComposeNodes

/**
 * A container pair during and after wrapper folding, see [prepareContainerPair].
 *
 * @property compose Compose container to compare.
 * @property contentFigma Design container to compare.
 * @property missingLabel Design text that grouping kept apart because Compose has no partner for it.
 */
internal data class PreparedContainerPair(
    val compose: ContainerNode,
    val contentFigma: ContainerNode,
    val missingLabel: TextNode? = null
)

/**
 * Folds the wrappers of both containers so their children can be paired. Each step reads the result
 * of the steps before it, so the order must not change:
 * 1. Leave out design shadows and a painted background shape, see [withoutBackdrop].
 * 2. Fold single-child wrappers, first in Compose and then in the design, see [foldWrappers].
 * 3. Turn margin and grouping frames into spacing, see [foldGrouping].
 * 4. Move the design's remaining padding to where Compose has it, see [alignDesignPadding].
 *
 * @return The Compose container and the design container to compare, with a design label
 * that grouping left without a Compose partner.
 */
internal fun prepareContainerPair(
    figma: ContainerNode,
    compose: ContainerNode,
    context: ValidationContext
): PreparedContainerPair {
    val hints = context.run.matchHints
    val surfaces = withoutBackdrop(figma, compose, context)
    val folded = foldWrappers(surfaces.contentFigma, surfaces.compose, hints, context.parent.isBar)
    val grouped = foldGrouping(folded.contentFigma, folded.compose, hints)
    return grouped.copy(contentFigma = alignDesignPadding(grouped.contentFigma, grouped.compose, hints))
}

/** Leaves out design shadow layers, and a background shape that the code draws as a picture. */
private fun withoutBackdrop(
    figma: ContainerNode,
    compose: ContainerNode,
    context: ValidationContext
): PreparedContainerPair {
    val hints = context.run.matchHints
    val strippedOuter = stripDesignShadowLayers(figma, hints)
    val surface = strippedOuter.copy(children = stripChildDesignShadowLayers(strippedOuter.children, hints))
    // A round button drawn as `Box { Image(circle); Image(icon) }` has its circle in the code as a
    // picture, so both the picture and the paint of the design shape are left out.
    val composeContent = DrawnBackdrop.withoutPicture(figma, compose, hints)
    val design = if (composeContent === compose) surface
        else DrawnBackdrop.withoutSurfacePaint(surface, compose, context)
    return PreparedContainerPair(composeContent, design)
}

/** Folds single-child wrappers on both sides. The design is folded to fit the folded Compose container. */
private fun foldWrappers(
    figma: ContainerNode,
    compose: ContainerNode,
    hints: LayoutMatchHints,
    isBarSlot: Boolean
): PreparedContainerPair {
    val foldedCompose = foldSingleChildComposeContainer(
        // `Column { Row(); HorizontalDivider() }` against a design frame with a stroke is
        // compared as the column with a border, so the row pairs with the frame's child.
        compose = foldEdgeDividerIntoBorder(compose, figma),
        figma = figma,
        matchHints = hints,
        isBarSlot = isBarSlot
    ) as ContainerNode
    val foldedFigma = foldSingleChildFigmaContainer(figma, foldedCompose, hints) as ContainerNode
    return PreparedContainerPair(foldedCompose, foldedFigma)
}

/**
 * Turns frames that only group children or hold a margin into spacing on both sides. The margins stay
 * when a wrapped section matches on both sides, see [SiblingMarginAlignment.hasMatchingWrappedSection].
 */
private fun foldGrouping(
    figma: ContainerNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): PreparedContainerPair {
    val keepWrappedMargin = SiblingMarginAlignment.hasMatchingWrappedSection(figma, compose, hints)
    val unwrappedCompose = foldComposeSameDirectionRepeatWrappers(compose, figma, hints)
    if (keepWrappedMargin) return PreparedContainerPair(unwrappedCompose, figma)
    val foldedCompose = foldComposeTextMainAxisMargins(unwrappedCompose, figma)
    val grouped = foldFigmaGroupingWrappers(figma, foldedCompose, hints)
    return PreparedContainerPair(foldedCompose, grouped.container, grouped.missingLabel)
}

/** Moves padding on the design's icon box, trailing group and edge children to where Compose has it. */
private fun alignDesignPadding(
    figma: ContainerNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode {
    val iconBox = normalizeFigmaIconBoxContainer(figma, compose, hints)
    val separated = separateTrailingGroup(iconBox, compose, hints)
    // `Row(Modifier.padding(end = 16.dp)) { ...; Row { ... } }` against a design row whose last
    // child holds the 16dp end inset: the inset is moved onto the design row before pairing.
    return moveEdgeChildInsetToParent(
        stripDesignShadowLayers(separated, hints), compose, ValidationContext.DESIGN_ROUNDING_DP
    )
}

/**
 * Detects an undecorated vertical 2-child Figma container `[styledBox, textOnlyAuxiliary]`
 * paired with a flat styled Compose container (e.g. a Design Kit text field with supporting
 * text against a Compose `TextField` without `supportingText`), without relying on layer names.
 */
internal fun unwrapStyledChildWithMissingTextSlot(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): Pair<ContainerNode, LayoutNode>? {
    if (figma.direction.knownValue() != LayoutDirection.VERTICAL) return null
    if (!isNeutralInnerContainer(figma, matchHints)) return null
    val stripped = stripChildDesignShadowLayers(figma.children, matchHints)
    if (stripped.size != 2) return null
    val primary = stripped[0] as? ContainerNode ?: return null
    val auxiliary = stripped[1]
    if (primary.style.isUnset) return null
    if (!isTextOnlyAuxiliaryLayer(auxiliary, matchHints, maxDepth = 2)) return null
    if (compose.style.isUnset || compose.isOverlayOrScrollable) return null
    // Keep items like NavigationRailItem (`[Icon, Text]`) paired with `[ActivePill, Label]`
    // rather than treating the label as a missing supporting-text slot.
    val composeVisual = filterVisualComposeNodes(compose.children)
    if (auxiliary is TextNode && composeVisual.lastOrNull() is TextNode) return null
    // Keep 2-layer Compose containers that already model [inputBox, supportingText].
    if (composeVisual.size == 2 && composeVisual[0] is ContainerNode && !(composeVisual[0] as ContainerNode).style.isUnset) {
        return null
    }
    return primary to auxiliary
}

private fun isTextOnlyAuxiliaryLayer(
    node: LayoutNode,
    matchHints: LayoutMatchHints,
    maxDepth: Int
): Boolean = when (node) {
    is TextNode -> true
    is ContainerNode -> maxDepth > 0 &&
        !node.isOverlay &&
        isUnstyledStaticContainer(node, matchHints) &&
        node.children.isNotEmpty() &&
        node.children.all { isTextOnlyAuxiliaryLayer(it, matchHints, maxDepth - 1) }
    else -> false
}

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
