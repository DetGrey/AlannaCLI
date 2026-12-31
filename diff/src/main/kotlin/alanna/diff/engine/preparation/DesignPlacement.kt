package alanna.diff.engine.preparation

import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.diff.engine.folding.CentredInset
import alanna.diff.engine.folding.isConfirmedUndecorated
import alanna.diff.engine.pairing.ChildAlignmentStep
import alanna.diff.engine.pairing.FreePositionPlacement
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.hasEqualPadding
import alanna.diff.shared.isPlainStack
import alanna.diff.shared.isWithinDesignRounding

/**
 * Returns the design container the rules compare with the Compose container. Padding that only
 * centres a text slot is removed, and so is padding where the code centres its content in the
 * same outer size, see [CentredInset]. A container placed by position without Auto Layout gets
 * the inset its position implies.
 */
internal fun resolveDesignForRules(
    contentFigma: ContainerNode,
    compose: ContainerNode,
    effectiveCompose: ContainerNode,
    context: ValidationContext,
    centeredSlot: Boolean
): ContainerNode {
    val design = when {
        centeredSlot -> withoutCenteredTextPadding(contentFigma)
        // A design child that fills a centred row with equal top and bottom padding sits where
        // a hugging child centred by `verticalAlignment = CenterVertically` sits.
        isCenteredFillLikeHug(contentFigma, effectiveCompose, context) ->
            withComposeVerticalPlacement(contentFigma, effectiveCompose)
        else -> contentFigma
    }.let { CentredInset.remove(it, effectiveCompose, context) }
        .let { CentredInset.addUnseenPadding(it, effectiveCompose, context) }
    // A frame without Auto Layout places this child by position, not by padding.
    val freeParent = context.parent.freePositionParent
    val sectionBounds = context.pair.sectionBounds
    return when {
        context.run.matchHints.compose.navigationRegion(compose) != null -> design
        // A row of loose layers, e.g. `Icon, Text, Icon` for a padded `Row`, is placed from the
        // edges of the painted card, not from the design group that hugs its layers.
        sectionBounds != null && design.direction.knownValue() == LayoutDirection.HORIZONTAL ->
            FreePositionPlacement.withSurfaceInset(
                design, effectiveCompose, sectionBounds, context.parent.surfaceBounds, context.run.matchHints
            )
        freeParent == null -> design
        else -> FreePositionPlacement.withPositionInset(
            design, compose, effectiveCompose, freeParent, context.run.matchHints, ValidationContext.DESIGN_ROUNDING_DP,
            sectionBounds
        )
    }
}

/** Identifies an undecorated input slot whose sole optional label is centered by its Compose row. */
internal fun hasCenteredTextSlot(
    figma: ContainerNode,
    compose: ContainerNode,
    steps: List<ChildAlignmentStep>,
    context: ValidationContext
): Boolean {
    if (!isCentredSlot(figma, compose, context)) return false
    val pair = steps.singleOrNull() as? ChildAlignmentStep.MatchedPair ?: return false
    val design = pair.figma as? TextNode ?: return false
    val label = pair.compose as? TextNode ?: return false
    if (!label.isOptional || design.text != label.text || label.text.isBlank()) return false
    val padding = figma.padding.knownValue() ?: return false
    return padding.isZeroOn(LayoutAxis.HORIZONTAL) && hasEqualPadding(padding, LayoutAxis.VERTICAL) &&
        LayoutAxis.VERTICAL.edges.none { edge -> padding.effectiveDp(edge).knownValue()?.let { it < 0f } == true }
}

/** Returns `true` for a plain `Box` that fills the free width of a vertically centred row, against an undecorated frame. */
private fun isCentredSlot(figma: ContainerNode, compose: ContainerNode, context: ValidationContext): Boolean =
    context.parent.composeCentersTextVertically && compose.isPlainStack &&
        compose.constraints.weight.knownValue()?.fill?.knownValue() == true &&
        compose.constraints.vertical == IrValue.Absent &&
        isConfirmedUndecorated(figma, context.run.matchHints)

/** Removes the symmetric space supplied by the surrounding row's center alignment. */
private fun withoutCenteredTextPadding(figma: ContainerNode): ContainerNode =
    figma.copy(padding = IrValue.Known(PaddingValues()))

/**
 * Returns `true` when a design child and a Compose child place their content at the same
 * vertical position inside a row, although their raw padding and sizing differ.
 *
 * The design child fills the row's height (FILL, or a fixed height equal to the row's measured
 * height), has equal top and bottom padding and centres its
 * content vertically. The Compose child hugs its content inside a `Row` with
 * `verticalAlignment = CenterVertically` and has equal (or no) top and bottom padding. Both put
 * the content in the middle of the row, so only the horizontal values are still compared.
 * A design child with a background or border is kept as it is, because its filled height is visible.
 *
 * @param figma Design container paired with [compose].
 * @param compose Compose container paired with [figma].
 * @param context Context of the pair, with the parent directions on both sides.
 * @return `true` when the vertical padding and sizing of [figma] should be read from [compose].
 */
private fun isCenteredFillLikeHug(
    figma: ContainerNode,
    compose: ContainerNode,
    context: ValidationContext
): Boolean {
    if (!context.parent.composeCentersTextVertically ||
        context.parent.direction.knownValue() != LayoutDirection.HORIZONTAL
    ) return false
    if (!fillsParentHeight(figma, context)) return false
    if (figma.style.background != IrValue.Absent || figma.style.border != IrValue.Absent) return false
    // Content is centred on the vertical axis: counter CENTER in a row, primary CENTER in a column.
    val centersContent = when (figma.direction.knownValue()) {
        LayoutDirection.HORIZONTAL -> figma.alignment.counter.knownValue() == CounterAlignment.CENTER
        LayoutDirection.VERTICAL -> figma.alignment.primary.knownValue() == PrimaryAlignment.CENTER
        else -> false
    }
    if (!centersContent) return false
    val composeVertical = compose.constraints.vertical
    if (composeVertical != IrValue.Absent && composeVertical.knownValue() != SizingRule.HUG) return false
    val figmaPadding = figma.padding.knownValue() ?: return false
    if (!hasEqualPadding(figmaPadding, LayoutAxis.VERTICAL)) return false
    val composePadding = compose.padding.knownOrZero() ?: return false
    return hasEqualPadding(composePadding, LayoutAxis.VERTICAL)
}

/**
 * Returns `true` when the design child takes the full height of its row: it is set to FILL, or it
 * has a fixed height that equals the row's measured height, e.g. a 44dp tall child in a 44dp row.
 * A fixed child that alone gives a hugging row its height does not count: a 40dp button in a row
 * that is 40dp only because of the button keeps its own height, so it is still compared.
 *
 * @param figma Design child.
 * @param context Context holding the parent's measured bounds and the row's height owner.
 */
private fun fillsParentHeight(figma: ContainerNode, context: ValidationContext): Boolean {
    val vertical = figma.constraints.vertical.knownValue()
    if (vertical is SizingRule.FILL) return true
    val fixedDp = vertical?.fixedDpOrNull() ?: return false
    if (figma.id != null && figma.id == context.parent.designHeightOwnerId) return false
    val parent = context.parent.designBounds ?: return false
    return isWithinDesignRounding(fixedDp, parent.height)
}

/**
 * Copies the Compose child's top and bottom padding and vertical sizing onto the design child.
 * Start and end padding stay from the design, so a horizontal difference is still reported.
 *
 * @param figma Design container accepted by [isCenteredFillLikeHug].
 * @param compose Compose container paired with [figma].
 * @return The design container used for the pair's rules.
 */
private fun withComposeVerticalPlacement(figma: ContainerNode, compose: ContainerNode): ContainerNode {
    val figmaPadding = figma.padding.knownValue() ?: return figma
    val composePadding = compose.padding.knownValue() ?: PaddingValues()
    val padding = figmaPadding.copy(
        topDp = composePadding.effectiveDp(PaddingEdge.TOP).knownValue() ?: 0f,
        bottomDp = composePadding.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: 0f,
        contributions = figmaPadding.contributions - PaddingEdge.TOP - PaddingEdge.BOTTOM
    )
    return figma.copy(
        padding = IrValue.Known(padding),
        constraints = figma.constraints.copy(vertical = compose.constraints.vertical)
    )
}
