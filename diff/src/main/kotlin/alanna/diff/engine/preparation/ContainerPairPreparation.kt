package alanna.diff.engine.preparation

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.TextNode
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.DrawnBackdrop
import alanna.diff.engine.folding.flattenFigmaGridRows
import alanna.diff.engine.folding.foldComposeSameDirectionRepeatWrappers
import alanna.diff.engine.folding.foldComposeTextMainAxisMargins
import alanna.diff.engine.folding.foldDividerMargins
import alanna.diff.engine.folding.foldEdgeDividerIntoBorder
import alanna.diff.engine.folding.foldSingleChildComposeContainer
import alanna.diff.engine.folding.foldSingleChildFigmaContainer
import alanna.diff.engine.folding.isNeutralInnerContainer
import alanna.diff.engine.folding.isUnstyledStaticContainer
import alanna.diff.engine.folding.moveEdgeChildInsetToParent
import alanna.diff.engine.folding.moveTextInsetsToParent
import alanna.diff.engine.folding.normalizeFigmaIconBoxContainer
import alanna.diff.engine.folding.stripChildDesignShadowLayers
import alanna.diff.engine.folding.stripDesignShadowLayers
import alanna.diff.engine.folding.withoutTabLines
import alanna.diff.engine.pairing.SiblingMarginAlignment
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.filterVisualComposeNodes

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
 * 2. Arrange a filled text field as the design does, see [fitFilledTextField], and fold single-child wrappers, first
 *    in Compose and then in the design, see [foldWrappers].
 * 3. Open a design frame whose side padding the code has on each child or on each item of a loop, see
 *    [moveGroupInsetToChildren] and [moveSectionGroupInsetToItems].
 * 4. Turn margin and grouping frames into spacing, and leave out lines a tab row draws, see [foldGrouping].
 * 5. Move the design's remaining padding to where Compose has it, see [alignDesignPadding] and
 *    [moveColumnPaddingToLayers].
 * 6. Leave out the insets of a dialog or sheet whose control draws its own, see [withoutControlInsets].
 * 7. Read a Compose margin as padding when neither side draws an edge, see [readMarginAsPadding].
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
    val field = fitFilledTextField(surfaces.contentFigma, surfaces.compose)
    val folded = foldWrappers(surfaces.contentFigma, field, hints, context.parent.isBar)
    val withoutInset = moveGroupInsetToChildren(folded.contentFigma, folded.compose, hints)
    val ungrouped = moveSectionGroupInsetToItems(withoutInset, folded.compose, hints)
    val grouped = foldGrouping(ungrouped, folded.compose, hints)
    val padded = alignDesignPadding(grouped.contentFigma, grouped.compose, hints)
    val design = withoutControlInsets(moveColumnPaddingToLayers(padded, grouped.compose), grouped.compose)
    return grouped.copy(contentFigma = design, compose = readMarginAsPadding(design, grouped.compose))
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
    val normalizedFigma = flattenFigmaGridRows(foldedFigma, foldedCompose, hints)
    return PreparedContainerPair(foldedCompose, normalizedFigma)
}

/**
 * Turns frames that only group, place or hold a margin around children into spacing on both sides, and leaves out the
 * design's lines around tabs once the tab row is a direct child, see [withoutTabLines]. The margins stay when a
 * wrapped section matches on both sides, see [SiblingMarginAlignment.hasMatchingWrappedSection].
 */
private fun foldGrouping(
    figma: ContainerNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): PreparedContainerPair {
    val keepWrappedMargin = SiblingMarginAlignment.hasMatchingWrappedSection(figma, compose, hints)
    val withoutLayers = openPlacementLayers(compose, figma, hints)
    val withoutLoopWrappers = foldComposeSameDirectionRepeatWrappers(withoutLayers, figma, hints)
    val withoutGroups = openComposeGroups(withoutLoopWrappers, figma, hints)
    val design = withoutTabLines(figma, withoutGroups)
    val unwrappedCompose = openRowsAroundControls(withoutGroups, design, hints)
    if (keepWrappedMargin) return PreparedContainerPair(unwrappedCompose, design)
    val foldedCompose = foldDividerMargins(foldComposeTextMainAxisMargins(unwrappedCompose, design), design)
    val grouped = foldFigmaGroupingWrappers(design, foldedCompose, hints)
    return PreparedContainerPair(foldedCompose, grouped.container, grouped.missingLabel)
}

/** Moves padding on the design's icon box, trailing group, texts and edge children to where Compose has it. */
private fun alignDesignPadding(
    figma: ContainerNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode {
    val iconBox = normalizeFigmaIconBoxContainer(figma, compose, hints)
    val separated = separateTrailingGroup(iconBox, compose, hints)
    val opened = moveTextInsetsToParent(stripDesignShadowLayers(separated, hints), compose, hints)
    // `Row(Modifier.padding(end = 16.dp)) { ...; Row { ... } }` against a design row whose last
    // child holds the 16dp end inset: the inset is moved onto the design row before pairing.
    return moveEdgeChildInsetToParent(opened, compose, ValidationContext.DESIGN_ROUNDING_DP)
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
