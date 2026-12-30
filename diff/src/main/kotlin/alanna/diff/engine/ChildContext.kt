package alanna.diff.engine

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.core.ir.toTextAlign
import alanna.diff.engine.pairing.FreePositionPlacement
import alanna.diff.engine.preparation.hasCenteredTextSlot
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isWithinDesignRounding

/**
 * Returns the context the children of a container pair are checked in: the parent's direction, name, measured
 * bounds and the width its Compose children can use.
 *
 * @param parentFigma Design container.
 * @param parentCompose Compose container or choice paired with [parentFigma].
 * @param context Context of the container pair itself.
 */
internal fun contextForChildren(
    parentFigma: ContainerNode,
    parentCompose: LayoutNode,
    context: ValidationContext
): ValidationContext {
    val parentContext = context.withParent(
        direction = parentFigma.direction,
        containerLabel = parentFigma.name ?: parentCompose.name,
        siblingCount = parentFigma.children.size,
        // A custom bar marked as navigation, e.g. `AppTopBar { Row { Box(weight) ... } }`, has slots too.
        isBar = isBarContainer(parentCompose, context.run.matchHints),
        parentFigmaPrimaryAlignment = parentFigma.alignment.primary
    )
    val withWidth = if (parentCompose is ContainerNode) {
        parentContext.withComposeWidthForChildren(parentCompose)
    } else {
        parentContext.copy(parent = parentContext.parent.copy(composeMaxWidthDp = null, isVerticalLazyList = false))
    }
    return withWidth.copy(
        parent = withWidth.parent.copy(
            designBounds = innerDesignBounds(parentFigma, context.run.matchHints),
            designHeightOwnerId = designHeightOwnerId(parentFigma, context)
        )
    )
}

/**
 * Adds what only applies to children that are paired one to one, such as how the parent places a text or a
 * freely positioned child.
 *
 * @param childContext Context from [contextForChildren].
 * @param parentFigma Design container.
 * @param parentCompose Compose container or choice paired with [parentFigma].
 * @param context Context of the container pair itself.
 * @param centeredTextSlot Whether the pair is a slot that only centres one text, see [hasCenteredTextSlot].
 */
internal fun contextForPairedChildren(
    childContext: ValidationContext,
    parentFigma: ContainerNode,
    parentCompose: LayoutNode,
    context: ValidationContext,
    centeredTextSlot: Boolean
): ValidationContext = childContext.copy(
    parent = childContext.parent.copy(
        hasOneWeightPerSide = hasOneWeight(parentFigma) && hasOneWeight(parentCompose),
        composeCentersTextVertically = centersChildrenAcross(parentCompose, LayoutDirection.HORIZONTAL),
        composeCentersHorizontally = centersChildrenAcross(parentCompose, LayoutDirection.VERTICAL),
        freePositionParent = FreePositionPlacement.parentFor(parentFigma, parentCompose, context.run.matchHints),
        composeTextPlacement = childTextPlacement(parentCompose),
        surfaceBounds = context.pair.loopItemSurface,
        figmaWeightCount = parentFigma.children.count { it.constraints.weight is IrValue.Known },
        isScaffold = (parentCompose as? ContainerNode)?.role == ContainerRole.SCAFFOLD
    ),
    pair = childContext.pair.copy(compareTextInSharedSlot = centeredTextSlot)
)

/**
 * Returns `true` when [parent] lays out its children in [direction] and centres them on the other axis, e.g. a
 * `Row(verticalAlignment = Alignment.CenterVertically)` for the horizontal direction.
 */
private fun centersChildrenAcross(parent: LayoutNode, direction: LayoutDirection): Boolean =
    parent is ContainerNode &&
        parent.direction.knownValue() == direction &&
        parent.alignment.counter.knownValue() == CounterAlignment.CENTER

/**
 * Returns `true` when exactly one child of [parent] has a weight. A condition or loop can hold more weights, so the
 * number is then not known.
 */
private fun hasOneWeight(parent: LayoutNode): Boolean =
    parent is ContainerNode &&
        parent.children.none { it is ChoiceNode || it is RepeatNode } &&
        parent.children.count { it.constraints.weight != IrValue.Absent } == 1

/**
 * Returns `true` for a Compose bar whose children are slots, such as a Material `TopAppBar`
 * or a custom bar marked as a navigation region, e.g. the row inside `AppTopBar(...)`.
 *
 * @param compose Compose container to check.
 * @param hints Comparison hints holding the marked navigation regions.
 */
internal fun isBarContainer(compose: LayoutNode, hints: LayoutMatchHints): Boolean =
    (compose as? ContainerNode)?.role == ContainerRole.TOP_APP_BAR || hints.compose.navigationRegion(compose) != null

/**
 * Returns the measured bounds of [parentFigma] minus its padding: the space its children
 * share. A frame 375dp wide with 16dp padding on both sides gives a 343dp wide space.
 *
 * @param parentFigma Design parent of the pair being scheduled.
 * @param hints Hints holding the measured design bounds.
 * @return The inner bounds, or `null` when the bounds or the padding are not known.
 */
private fun innerDesignBounds(parentFigma: ContainerNode, hints: LayoutMatchHints): DesignBounds? {
    val bounds = hints.findDesignBounds(parentFigma) ?: return null
    val padding = parentFigma.padding.knownOrZero()?.takeIf { it.contributions.isEmpty() } ?: return null
    return DesignBounds(
        left = bounds.left + padding.startDp,
        top = bounds.top + padding.topDp,
        right = bounds.right - padding.endDp,
        bottom = bounds.bottom - padding.bottomDp
    )
}

/**
 * Returns the ID of the one child that alone sets the height of a hugging design row. A row
 * that hugs a 40dp button and a 20dp text is 40dp tall because of the button, so the button
 * does not fill a height that something else gave the row.
 *
 * @param parentFigma Design parent of the pair being scheduled.
 * @param context Context holding the design bounds.
 * @return The child's ID, or `null` when the row's height is fixed, filled or set by several children.
 */
private fun designHeightOwnerId(parentFigma: ContainerNode, context: ValidationContext): String? {
    if (parentFigma.direction.knownValue() != LayoutDirection.HORIZONTAL) return null
    if (parentFigma.constraints.vertical.knownValue() != SizingRule.HUG) return null
    val inner = innerDesignBounds(parentFigma, context.run.matchHints) ?: return null
    val rowHeight = inner.height
    val tallest = parentFigma.children.filter { child ->
        val bounds = context.run.matchHints.findDesignBounds(child) ?: return@filter false
        isWithinDesignRounding(bounds.height, rowHeight)
    }
    return tallest.singleOrNull()?.id
}

/**
 * Returns where a container places a hugging text horizontally, e.g. CENTER for
 * `Box(contentAlignment = Alignment.Center) { Text("Title") }` or for a text in
 * `Column(horizontalAlignment = Alignment.CenterHorizontally) { ... }`. A box must hold only that text.
 * A column places each child on its own, so other children do not matter. Other containers give `null`.
 *
 * @param parentCompose Compose parent of the pair being scheduled.
 */
private fun childTextPlacement(parentCompose: LayoutNode): TextAlign? {
    if (parentCompose !is ContainerNode) return null
    val placesText = when (parentCompose.direction.knownValue()) {
        LayoutDirection.STACK -> filterVisualComposeNodes(parentCompose.children).singleOrNull() is TextNode
        LayoutDirection.VERTICAL -> true
        else -> false
    }
    // Both a `Box` and a `Column` keep their horizontal placement in the counter alignment.
    return if (placesText) parentCompose.alignment.counter.knownValue()?.toTextAlign() else null
}
