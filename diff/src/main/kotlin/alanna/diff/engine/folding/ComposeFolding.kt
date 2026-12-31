package alanna.diff.engine.folding

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isFullFill
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownOrZero
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.core.ir.orElse
import alanna.core.ir.toPrimary
import alanna.core.ir.toTextAlign
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.shared.contentAboveBackdrop
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isPlainLayout
import alanna.diff.shared.isPlainStack
import alanna.diff.shared.mayBeHidden
import alanna.diff.shared.reachesSingleIconLeaf
import alanna.diff.shared.singleChildChain

/**
 * Folds up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] Compose wrapper layers during diffing—preserving
 * `--dump-ir=compose` completely untouched. The steps run in this order:
 * 1. A box that only adds side insets around one text gives the text when [figma] is a text, e.g.
 *    `Box(Modifier.padding(horizontal = 16.dp)) { Text("Label") }` (see [unwrapPaddedComposeText]).
 * 2. Nothing is folded when the design draws two layers itself (see [drawsTwoLayers]).
 * 3. A section that can be expanded is folded when the design draws it collapsed (see [foldCollapsedSection]).
 * 4. Each layer is folded into the next by the first rule in [COMPOSE_FOLD_RULES] that applies.
 *
 * Bails out whenever [figma] itself explicitly declares a two-layer structure with a non-neutral
 * inner container so 2-layer Figma vs 2-layer Compose components continue to match 1:1.
 *
 * @param compose Candidate Compose [LayoutNode] being aligned or evaluated.
 * @param figma Optional corresponding Figma node, used to preserve genuine 2-layer pairs.
 * @param matchHints Design section hints confirming undecorated Figma frames.
 * @param isBarSlot True when [compose] is a direct child of a Material 3 top app bar or of a
 *   container marked as a top or bottom navigation region.
 * @return Folded Compose [ContainerNode], the wrapped text from step 1, or [compose] unchanged.
 */
internal fun foldSingleChildComposeContainer(
    compose: LayoutNode,
    figma: LayoutNode? = null,
    matchHints: LayoutMatchHints = LayoutMatchHints(),
    isBarSlot: Boolean = false
): LayoutNode {
    if (compose !is ContainerNode) return compose
    if (figma is TextNode) {
        unwrapPaddedComposeText(compose)?.let { return it.withOptionalityOf(compose) }
        unwrapTransparentTextButton(compose)?.let { return it.withOptionalityOf(compose) }
    }
    if (figma != null && isDesignIconTarget(figma)) {
        unwrapTransparentIconButton(compose, figma, matchHints)?.let { return it.withOptionalityOf(compose) }
        unwrapSoleRequiredIcon(compose)?.let { return it.withOptionalityOf(compose) }
    }
    if (drawsTwoLayers(figma, matchHints)) return compose
    foldCollapsedSection(compose, figma)?.let { return it }
    foldLayoutAroundLazyList(compose, figma)?.let { return it }

    var current: ContainerNode = compose
    repeat(MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH) {
        val layers = nextComposeLayers(current, figma, isBarSlot) ?: return current
        current = COMPOSE_FOLD_RULES.firstNotNullOfOrNull { rule -> rule.fold(layers) } ?: return current
    }
    return current
}

/**
 * A Compose wrapper and the container inside it, as seen by a [ComposeFoldRule].
 *
 * @property outer The wrapper, including layers that earlier steps have folded into it.
 * @property inner The container that [outer] shows as its content.
 * @property figma Design node paired with the outermost wrapper, or `null` when unknown.
 * @property isBarSlot `true` when the wrapper sits directly in a top app bar or a marked navigation bar.
 */
private class ComposeLayers(
    val outer: ContainerNode,
    val inner: ContainerNode,
    val figma: LayoutNode?,
    val isBarSlot: Boolean
)

/**
 * One pattern where a Compose wrapper and the container inside it are drawn as one layer.
 */
private fun interface ComposeFoldRule {
    /**
     * Returns the two layers as one container, or `null` when the pattern does not apply.
     */
    fun fold(layers: ComposeLayers): ContainerNode?
}

/**
 * The Compose patterns in the order they are tried. The first rule that applies is used, and the result can
 * be folded again, up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] layers. Add a new pattern as a rule here.
 */
private val COMPOSE_FOLD_RULES: List<ComposeFoldRule> = listOf(
    SurfaceWithLayoutBody,
    TransparentIconControl,
    BarSlotInset,
    TransparentBoxAroundContainer,
    PaddedBoxAroundLayout,
    ColumnAroundFillingRow,
    ListAroundLoopRow
)

/**
 * A `Card` or `Surface`, or a styled plain `Box`, around one unstyled `Column`, `Row` or `Box`, e.g.
 * `Card { Column(Modifier.padding(16.dp)) { ... } }`. Both are drawn as one painted container with padding.
 * A styled `Box` is only folded when its body has the same direction as the design.
 *
 * The body can also be a single text with its own padding, e.g. `Surface { Text("Label", Modifier.padding(8.dp)) }`.
 */
private object SurfaceWithLayoutBody : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? =
        if (applies(layers)) foldBodyInto(layers.outer, layers.inner) else null

    private fun applies(layers: ComposeLayers): Boolean {
        val outer = layers.outer
        val inner = layers.inner
        val figma = layers.figma
        val isSurface = outer.role == ContainerRole.SURFACE
        val isStyledBoxMatchingDesignDirection = outer.isPlainStack &&
            !outer.style.isUnset &&
            !outer.isOverlay &&
            (figma == null || (figma is ContainerNode && figma.direction == inner.direction))
        return (isSurface || isStyledBoxMatchingDesignDirection) &&
            !outer.isScrollable &&
            (inner.isPlainLayout || (isSurface && isPaddedText(inner))) &&
            !inner.isOverlayOrScrollable &&
            inner.style.isUnset &&
            inner.direction is IrValue.Known
    }

    /** `true` for the box that the parser puts around a text to hold the padding from the text's own modifier. */
    private fun isPaddedText(node: ContainerNode): Boolean = node.role == null && node.children.singleOrNull() is TextNode
}

/**
 * An `IconButton` that only adds a touch target around a styled or explicitly sized control, e.g.
 * `IconButton { Box(Modifier.size(32.dp).background(...)) { Icon(...) } }`. The design draws only the control.
 */
private object TransparentIconControl : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? =
        if (applies(layers.outer, layers.inner)) promoteInnerComposeControl(layers.outer, layers.inner) else null

    private fun applies(outer: ContainerNode, inner: ContainerNode): Boolean {
        if (outer.role != ContainerRole.ICON_BUTTON || outer.isOverlayOrScrollable) return false
        if (outer.style.background != IrValue.Absent || outer.style.border != IrValue.Absent) return false
        if (!outer.padding.isAbsentOrZero()) return false
        if (outer.constraints.horizontal != IrValue.Absent || outer.constraints.vertical != IrValue.Absent) return false
        return !inner.style.isUnset ||
            inner.constraints.horizontal is IrValue.Known ||
            inner.constraints.vertical is IrValue.Known
    }
}

/**
 * An unstyled `Box` in a slot of a top app bar or navigation bar that only places a control, e.g.
 * `Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { TextButton(...) }`. The control takes
 * over the slot's weight and horizontal placement.
 */
private object BarSlotInset : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? {
        if (!isBarSlotInsetWrapper(layers.outer, layers.isBarSlot)) return null
        return promoteInnerComposeControl(layers.outer, layers.inner).withSlotPlacement(layers.outer)
    }
}

/**
 * An unstyled, unpadded plain `Box` without fixed dimensions or non-default alignment wrapping a
 * single container (e.g. a clickable wrapper around an input field). Promotes the inner container
 * while retaining any constraints (such as `fillMaxWidth` or `weight`) from the outer `Box`.
 */
private object TransparentBoxAroundContainer : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? {
        val outer = layers.outer
        val inner = layers.inner
        if (!applies(outer, inner, layers.figma)) return null
        return inner.copy(
            isOptional = outer.isOptional || inner.isOptional,
            constraints = inner.constraints.orElse(outer.constraints)
        )
    }

    private fun applies(outer: ContainerNode, inner: ContainerNode, figma: LayoutNode?): Boolean {
        if (!isCandidateOuter(outer) || inner.isOverlay) return false
        return figma == null || (figma is ContainerNode && figma.direction == inner.direction)
    }

    fun isCandidateOuter(outer: ContainerNode): Boolean =
        outer.isPlainStack && outer.padding.isAbsentOrZero() && isUnstyledStack(outer)

    /** Returns `true` for a stack that draws nothing and does not size or move its content. */
    fun isUnstyledStack(outer: ContainerNode): Boolean {
        if (outer.direction.knownValue() != LayoutDirection.STACK) return false
        if (outer.isOverlayOrScrollable || outer.hasUnreadModifier) return false
        return outer.style.isUnset && hasNoFixedAxis(outer) && hasDefaultStartAlignment(outer)
    }

    private fun hasNoFixedAxis(outer: ContainerNode): Boolean =
        outer.constraints.horizontal.knownValue() !is SizingRule.FIXED &&
            outer.constraints.vertical.knownValue() !is SizingRule.FIXED

    private fun hasDefaultStartAlignment(outer: ContainerNode): Boolean {
        val primary = outer.alignment.primary.knownValue()
        val counter = outer.alignment.counter.knownValue()
        return (primary == null || primary == PrimaryAlignment.START) &&
            (counter == null || counter == CounterAlignment.START)
    }
}

/**
 * An unstyled box with padding around one unstyled `Row` or `Column`, e.g.
 * `Box(Modifier.padding(16.dp)) { Row(Arrangement.spacedBy(8.dp)) { ... } }`. The design draws both as one frame with
 * padding, so they are only folded when the design has the direction of the layout inside. The box can also be a
 * wrapper that the parser reads as a stack without a role, such as `BoxWithConstraints`.
 */
private object PaddedBoxAroundLayout : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? {
        val outer = layers.outer
        val inner = layers.inner
        val design = layers.figma as? ContainerNode ?: return null
        if (!isPaddedBox(outer)) return null
        if (!inner.isPlainLayout || inner.isOverlayOrScrollable || inner.hasUnreadModifier || !inner.style.isUnset) return null
        return if (design.direction == inner.direction) foldBodyInto(outer, inner) else null
    }

    fun isPaddedBox(outer: ContainerNode): Boolean =
        (outer.role == null || outer.isPlainStack) &&
            !outer.padding.isAbsentOrZero() && TransparentBoxAroundContainer.isUnstyledStack(outer)
}

/**
 * An unstyled `Column` around one unstyled `Row` that fills its width, e.g.
 * `Column(Modifier.padding(16.dp)) { Row(Modifier.fillMaxWidth()) { ... } }`. Both are drawn as one row with padding,
 * so they are only folded when the design has a row with several children. A column with a height of its own places
 * the row in it and is kept.
 */
private object ColumnAroundFillingRow : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? {
        val design = layers.figma as? ContainerNode ?: return null
        if (design.direction.knownValue() != LayoutDirection.HORIZONTAL || design.children.size < 2) return null
        return if (isPlainColumn(layers.outer) && isFillingRow(layers.inner)) foldBodyInto(layers.outer, layers.inner) else null
    }

    /** A leftover `Spacer` beside the row moves it, so the column must have no other child at all. */
    private fun isPlainColumn(outer: ContainerNode): Boolean =
        outer.direction.knownValue() == LayoutDirection.VERTICAL && drawsOnlyChildren(outer) && outer.children.size == 1

    private fun isFillingRow(inner: ContainerNode): Boolean =
        inner.direction.knownValue() == LayoutDirection.HORIZONTAL && drawsOnlyChildren(inner) &&
            inner.margin.isAbsentOrZero() && inner.constraints.horizontal.knownValue()?.isFullFill == true

    private fun drawsOnlyChildren(node: ContainerNode): Boolean =
        node.isPlainLayout && !node.isOverlayOrScrollable && !node.hasUnreadModifier && node.style.isUnset &&
            node.constraints.vertical == IrValue.Absent
}

/**
 * A row, column or lazy list around one invisible container in the same direction that only holds a loop, e.g.
 * `LazyRow { item { Row(Arrangement.spacedBy(8.dp)) { for (tag in tags) Chip(tag) } } }`. Both are drawn as one row
 * of items. The outer container keeps its size, padding and placement and takes the inner spacing.
 */
private object ListAroundLoopRow : ComposeFoldRule {
    override fun fold(layers: ComposeLayers): ContainerNode? {
        val outer = layers.outer
        val inner = layers.inner
        if (!isPlainList(outer) || !isInvisibleLoop(inner) || outer.direction != inner.direction) return null
        val counter = if (inner.alignment.counter == IrValue.Absent) outer.alignment.counter else inner.alignment.counter
        return outer.copy(
            children = inner.children,
            spacing = inner.spacing,
            spacingLocations = inner.spacingLocations,
            alignment = outer.alignment.copy(counter = counter)
        )
    }

    /** A leftover `Spacer` beside the inner container moves it, so [outer] must have no other child at all. */
    private fun isPlainList(outer: ContainerNode): Boolean =
        (outer.isPlainLayout || outer.isLazyContainer) && !outer.isOverlay &&
            outer.direction is IrValue.Known && outer.children.size == 1

    private fun isInvisibleLoop(inner: ContainerNode): Boolean {
        if (!inner.isPlainLayout || inner.isOverlayOrScrollable || inner.isOptional || inner.hasUnreadModifier) return false
        if (!inner.style.isUnset || !inner.padding.isAbsentOrZero() || !inner.margin.isAbsentOrZero()) return false
        if (inner.constraints != SizingConstraints()) return false
        return filterVisualComposeNodes(inner.children).singleOrNull() is RepeatNode
    }
}

/**
 * Returns `true` when the design has a layer of its own inside its only frame, e.g. a card with a painted
 * body. A Compose component with two layers is then compared layer by layer.
 */
private fun drawsTwoLayers(figma: LayoutNode?, matchHints: LayoutMatchHints): Boolean {
    if (figma !is ContainerNode || figma.children.size != 1) return false
    val inner = stripDesignShadowLayers(figma, matchHints).children.singleOrNull() as? ContainerNode ?: return false
    return !isNeutralInnerContainer(inner, matchHints)
}

/**
 * Finds the container that [outer] shows as its content, so the fold rules can compare the two layers.
 *
 * @param outer Wrapper, possibly with earlier layers folded into it.
 * @param figma Design node paired with the outermost wrapper, or `null` when unknown.
 * @param isBarSlot `true` when the wrapper sits directly in a top app bar or a marked navigation bar.
 * @return Both layers, or `null` when [outer] does not wrap one container.
 */
private fun nextComposeLayers(outer: ContainerNode, figma: LayoutNode?, isBarSlot: Boolean): ComposeLayers? {
    // A surface such as `Card { Box { Image(Modifier.fillMaxSize()); Column { ... } } }` folds past
    // its background image into the `Column`, which holds the padding and spacing.
    val sole = filterVisualComposeNodes(outer.children).singleOrNull()
        ?: contentAboveBackdrop(outer).takeIf { outer.role == ContainerRole.SURFACE }
        ?: return null
    val inner = slotContent(outer, sole, figma, isBarSlot) ?: return null
    return ComposeLayers(outer, inner, figma, isBarSlot)
}

/**
 * Returns the container to fold into [outer] from its single visual child [sole].
 * In a navigation-bar slot the child can be a condition, e.g.
 * `when { isLoading -> Spinner(); label != null -> Action(label) }`. The branch that best
 * matches [figma] is chosen with [ChoiceBranchSelector], so the visible action is compared.
 *
 * @param outer Current wrapper being folded.
 * @param sole The wrapper's only visual child.
 * @param figma Design node paired with [outer], or `null` when unknown.
 * @param isSlot Whether [outer] sits directly in a top app bar or marked navigation bar.
 * @return The inner container, or `null` when nothing can be folded.
 */
private fun slotContent(
    outer: ContainerNode,
    sole: LayoutNode,
    figma: LayoutNode?,
    isSlot: Boolean
): ContainerNode? {
    if (sole is ContainerNode) return sole
    val canResolveChoice = isBarSlotInsetWrapper(outer, isSlot) ||
        TransparentBoxAroundContainer.isCandidateOuter(outer) || PaddedBoxAroundLayout.isPaddedBox(outer)
    if (sole !is ChoiceNode || figma == null || !canResolveChoice) return null
    return ChoiceBranchSelector().selectForSingleNode(figma, sole).nodes.singleOrNull() as? ContainerNode
}

/**
 * Returns `true` when [outer] is an unstyled, unsized plain stack (for example `Box`) directly in a navigation-bar slot that
 * only supplies horizontal positioning padding around its visual button child. A weight such as
 * `Modifier.weight(1f)` is allowed, because it only divides the bar between its slots.
 *
 * @param outer Outer `Box` inside a top app bar or marked navigation-bar slot.
 * @param isBarSlot Whether the current alignment context is such a slot.
 * @return `true` when [outer] is purely a slot inset wrapper.
 */
private fun isBarSlotInsetWrapper(
    outer: ContainerNode,
    isBarSlot: Boolean
): Boolean {
    if (!isBarSlot || !outer.isPlainStack) return false
    if (outer.direction.knownValue() != LayoutDirection.STACK || outer.isOverlayOrScrollable) return false
    if (!outer.style.isUnset) return false
    if (outer.constraints.horizontal != IrValue.Absent || outer.constraints.vertical != IrValue.Absent) return false
    return hasOnlyHorizontalOrZeroPadding(outer.padding)
}

/**
 * Returns `true` when [padding] introduces no concrete top or bottom inset (`0dp` or absent vertical edges).
 *
 * @param padding Padding [IrValue] from a `TopAppBar` slot `Box`.
 * @return `true` when vertical edges carry zero inset.
 */
private fun hasOnlyHorizontalOrZeroPadding(padding: IrValue<PaddingValues>): Boolean {
    if (padding.isAbsentOrZero()) return true
    val known = (padding as? IrValue.Known)?.value ?: return false
    return known.topDp == 0f &&
        known.bottomDp == 0f &&
        known.contributions[PaddingEdge.TOP].isNullOrEmpty() &&
        known.contributions[PaddingEdge.BOTTOM].isNullOrEmpty()
}

/**
 * Moves the horizontal placement of a slot box onto the control it wraps.
 * `Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Row { Text("Next") } }`
 * places a hugging row at the end of the slot, which equals a filling row whose content is
 * arranged at the end. The placement only moves when the control has no width of its own.
 *
 * @param slot The bypassed `Box`, whose counter alignment is its horizontal alignment.
 * @return This control with the slot's horizontal placement, or unchanged.
 */
private fun ContainerNode.withSlotPlacement(slot: ContainerNode): ContainerNode {
    if (constraints.horizontal !is IrValue.Absent && constraints.horizontal.knownValue() != SizingRule.HUG) return this
    val horizontal = slot.alignment.counter.knownValue() ?: return this
    return when (direction.knownValue()) {
        LayoutDirection.HORIZONTAL -> copy(alignment = alignment.copy(primary = IrValue.Known(horizontal.toPrimary())))
        LayoutDirection.VERTICAL -> copy(alignment = alignment.copy(counter = IrValue.Known(horizontal)))
        else -> this
    }
}

/**
 * Promotes [inner] through a transparent outer touch-target or slot-inset wrapper while
 * retaining optionality, weight, offset, and self-alignment declared on [outer].
 *
 * @param outer Transparent outer wrapper node being bypassed.
 * @param inner Visual inner container being promoted.
 * @return Promoted [ContainerNode] carrying merged outer metadata.
 */
private fun promoteInnerComposeControl(
    outer: ContainerNode,
    inner: ContainerNode
): ContainerNode = inner.copy(
    isOptional = outer.isOptional || inner.isOptional,
    constraints = inner.constraints.copy(
        weight = outer.constraints.weight.orElse(inner.constraints.weight),
        offset = outer.constraints.offset.orElse(inner.constraints.offset),
        hasSelfAlignment = outer.constraints.hasSelfAlignment || inner.constraints.hasSelfAlignment,
        selfAlignment = outer.constraints.selfAlignment.orElse(inner.constraints.selfAlignment)
    )
)

/**
 * Folds the layout container [body] into the container around it. The outer container keeps its style and
 * takes the body's direction, alignment, spacing and children. Padding is added together, and a size that
 * only one of them sets is kept.
 *
 * @param outer Container that paints the surface, e.g. a `Card`.
 * @param body Unstyled layout container inside [outer], e.g. a `Column`.
 * @return One container that is drawn like both layers together.
 */
private fun foldBodyInto(outer: ContainerNode, body: ContainerNode): ContainerNode = outer.copy(
    direction = body.direction,
    spacing = body.spacing,
    spacingLocations = body.spacingLocations,
    alignment = body.alignment,
    padding = combineComposePadding(outer.padding, body.padding),
    paddingLocations = mergePaddingLocations(outer.paddingLocations, body.paddingLocations),
    children = body.children,
    flow = body.flow,
    grid = body.grid,
    constraints = outer.constraints.orElse(body.constraints),
    isOptional = outer.isOptional || body.isOptional
)

/**
 * Combines outer surface padding and inner body padding additively while preserving `Unknown`
 * contributions when either side cannot be resolved statically.
 *
 * @param outer Padding declared on the outer `Card`/`Surface`.
 * @param inner Padding declared on the inner `Column`/`Row`.
 * @return Combined [IrValue] padding for diff comparison.
 */
private fun combineComposePadding(
    outer: IrValue<PaddingValues>,
    inner: IrValue<PaddingValues>
): IrValue<PaddingValues> = outer.mergeWith(inner, "Combined padding is unknown")

/**
 * Merges source locations for each [PaddingEdge] across folded outer and inner Compose containers.
 *
 * @param outerLocations Padding source locations on the outer surface container.
 * @param innerLocations Padding source locations on the inner layout container.
 * @return Combined per-edge source location map preserving declaration order.
 */
private fun mergePaddingLocations(
    outerLocations: Map<PaddingEdge, List<SourceLocation>>,
    innerLocations: Map<PaddingEdge, List<SourceLocation>>
): Map<PaddingEdge, List<SourceLocation>> {
    if (innerLocations.isEmpty()) return outerLocations
    if (outerLocations.isEmpty()) return innerLocations
    return (outerLocations.keys + innerLocations.keys).associateWith { edge ->
        outerLocations[edge].orEmpty() + innerLocations[edge].orEmpty()
    }
}

/**
 * Folds a section that can be expanded into its always-shown body when the design draws it
 * collapsed. For example:
 *
 * ```kotlin
 * Column(Modifier.background(...).padding(horizontal = 16.dp)) {
 *     Row { Text("Pantry staples not added ($count)"); Icon(...) }
 *     if (expanded) FlowRow { ... }
 * }
 * ```
 *
 * against a design row with the label and an expand icon. The column keeps its own style, padding
 * and size, and takes the row's direction, alignment, spacing and children, like a `Card` folded into
 * its `Row`.
 *
 * This applies when [compose] is a layout container with exactly one child that is always shown,
 * a container, and every other child can be empty (an `if` without `else`, or a branch without
 * content). The design must draw only that child: below its frames with a single frame child, such
 * as `Pantry staples > Expandable section header`, it has as many children as the shown child, and
 * it fits the folded section at least as well as the whole section. A design of the
 * expanded state, or a row with `if (showDivider) Divider()` where the design draws the divider,
 * keeps the section whole.
 *
 * @param compose Compose container paired with [figma].
 * @param figma Design node, or `null` when there is none.
 * @return The folded section, or `null` when the pattern does not apply.
 */
private fun foldCollapsedSection(compose: ContainerNode, figma: LayoutNode?): ContainerNode? {
    if (figma !is ContainerNode || compose.role != ContainerRole.LAYOUT) return null
    if (compose.isOverlayOrScrollable) return null
    val children = filterVisualComposeNodes(compose.children)
    if (children.size < 2) return null
    val shown = children.filterNot { it.mayBeHidden }
    val body = shown.singleOrNull() as? ContainerNode ?: return null
    if (body.isOverlay) return null
    val folded = foldBodyInto(compose, body)
    // Look past design frames that only wrap one frame, e.g. a section around its header row.
    val shownDesign = singleChildChain(figma).filterIsInstance<ContainerNode>().last()
    if (shownDesign.children.size != filterVisualComposeNodes(body.children).size) return null
    val foldedScore = NodeSimilarityScorer.scoreNodePair(shownDesign, folded)
    return folded.takeIf { foldedScore >= NodeSimilarityScorer.scoreNodePair(shownDesign, compose) }
}

/**
 * Folds an undecorated `LAYOUT` container wrapping a single same-direction lazy list or grid
 * (plus any optional siblings that are absent in [figma]) into one container.
 *
 * The outer container's padding is combined with the lazy container's padding, while the lazy
 * container's spacing, scroll insets, role, and children are preserved. Optional siblings are
 * verified absent against [figma] via [ChoiceBranchSelector] so a visible bar or button in the
 * design keeps the wrapper intact.
 */
private fun foldLayoutAroundLazyList(compose: ContainerNode, figma: LayoutNode?): ContainerNode? {
    if (figma !is ContainerNode) return null
    val direction = unstyledLinearLayoutDirection(compose) ?: return null
    val visual = filterVisualComposeNodes(compose.children)
    val (optional, required) = visual.partition(::isVisuallyOptional)
    val soleRequired = required.singleOrNull() ?: return null
    val inner = resolveLazyContainer(soleRequired, figma) ?: return null
    if (!inner.isLazyContainer || !inner.style.isUnset || inner.direction.knownValue() != direction) return null
    if (optional.any { !isOptionalAbsentInDesign(it, inner, figma) }) return null

    return foldBodyInto(compose, inner).copy(
        scroll = inner.scroll,
        role = inner.role,
        hasUnreadModifier = compose.hasUnreadModifier || inner.hasUnreadModifier
    )
}

/**
 * Returns the linear direction (`VERTICAL` or `HORIZONTAL`) of [compose] when it is an unstyled,
 * non-scrollable `LAYOUT` container with no explicit non-zero spacing, or `null` otherwise.
 */
private fun unstyledLinearLayoutDirection(compose: ContainerNode): LayoutDirection? {
    if (compose.role != ContainerRole.LAYOUT || compose.isOverlayOrScrollable || !compose.style.isUnset) return null
    val direction = compose.direction.knownValue()
    if (direction != LayoutDirection.VERTICAL && direction != LayoutDirection.HORIZONTAL) return null
    val spacing = compose.spacing.knownValue()
    if (spacing != null && spacing != Spacing.Uniform(0f)) return null
    return direction
}

/**
 * Resolves [node] to a direct [ContainerNode], following up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH]
 * nested [ChoiceNode] selections against [figma].
 */
private fun resolveLazyContainer(
    node: LayoutNode,
    figma: ContainerNode,
    remainingDepth: Int = MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH
): ContainerNode? {
    if (node is ContainerNode) return node
    if (node !is ChoiceNode || remainingDepth <= 0) return null
    val selected = ChoiceBranchSelector().selectForSingleNode(figma, node).nodes.singleOrNull() ?: return null
    return resolveLazyContainer(selected, figma, remainingDepth - 1)
}

private fun isVisuallyOptional(node: LayoutNode): Boolean =
    node.isOptional || (node is ChoiceNode && node.branches.any { filterVisualComposeNodes(it.nodes).isEmpty() })

private fun isOptionalAbsentInDesign(
    optionalNode: LayoutNode,
    lazyChild: ContainerNode,
    figma: ContainerNode
): Boolean {
    val choice = optionalNode as? ChoiceNode
        ?: ChoiceNode(listOf(ChoiceBranch(listOf(optionalNode))), isOptional = true)
    return ChoiceBranchSelector().selectInContainer(choice, listOf(lazyChild), figma.children).nodes.isEmpty()
}

/**
 * Returns the text inside a Compose box, so it can be compared with a design text, in three cases:
 * - The box only adds side insets: `Box(Modifier.padding(horizontal = 37.dp)) { Text("Message") }`
 *   draws the same text as the design layer; the insets only narrow the width the text can wrap in.
 * - The box is a slot that takes the free width and places one text in it:
 *   `Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text("Title", maxLines = 1) }`
 *   draws the text where a filling text with `TextAlign.Center` draws it. The text then takes the
 *   slot's width and weight, and the slot's horizontal placement as its alignment.
 * - The box is a plain `Box` with no size, padding or style of its own, e.g.
 *   `Box(contentAlignment = Alignment.Center) { Text("Save") }` inside a button. It takes the
 *   text's size, so its alignment does not move the text. Optional layers on top of the text, such
 *   as `if (loading) CircularProgressIndicator()`, are skipped, because a `Box` stacks them.
 *
 * The box is kept when it paints, clips, has a height of its own or adds top or bottom padding,
 * because then it changes where or how the text is drawn. A box with no insets and no size of its
 * own, such as `Column { Text("A") }`, is also kept here and left to the other folds.
 *
 * @param compose Compose container paired with a design text.
 * @return The wrapped [TextNode], with the slot's placement in the second case, or `null`.
 */
private fun unwrapPaddedComposeText(compose: ContainerNode): TextNode? {
    if (!compose.style.isUnset || compose.isOverlayOrScrollable) return null
    val isStack = compose.direction.knownValue() == LayoutDirection.STACK
    val text = soleRequiredTextChild(compose, isStack) ?: return null
    val box = compose.constraints
    // A synthetic padding wrapper around a Box-positioned text (e.g. `Text(Modifier.align(...).padding(...))`)
    // only positions the text inside its Box parent and draws the same text as a free-positioned design layer.
    if (isStack && compose.name == null && box.copy(selfAlignment = IrValue.Absent) == SizingConstraints(hasSelfAlignment = true)) {
        return text
    }
    val padding = compose.padding.knownOrZero() ?: return null
    // Only side insets are allowed, e.g. `padding(horizontal = 16.dp)`.
    if (!padding.isZeroOn(LayoutAxis.VERTICAL)) return null
    // A plain `Box` takes the text's size, whatever its `contentAlignment`.
    // A plain `Column { Text("A") }` with no insets is left to the other folds.
    if (box == SizingConstraints()) return if (padding.isZero && !isStack) null else text
    return textInWidthSlot(compose, text, padding)
}

/**
 * Returns the only text that [compose] always shows. In a `Box` this can also be the text of a condition, when only
 * one of its branches is a text, e.g. `Box { if (isEditing) TextField(...) else Text(name) }`.
 *
 * @param compose Container to look into.
 * @param isStack Whether [compose] draws its children on top of each other.
 */
private fun soleRequiredTextChild(compose: ContainerNode, isStack: Boolean): TextNode? {
    val visual = filterVisualComposeNodes(compose.children)
    // Optional layers only sit on top of the text in a `Box`; in a `Row` or `Column` they move it.
    val required = if (isStack) {
        visual.filterNot { it.mayBeHidden }
    } else {
        visual
    }
    if (!isStack && visual.size != 1) return null
    val sole = required.singleOrNull()
    if (!isStack || sole !is ChoiceNode) return sole as? TextNode
    return sole.branches.mapNotNull { it.nodes.singleOrNull() as? TextNode }.singleOrNull()
}

/**
 * Unwraps a transparent text button (no visible background or border) to its sole text child when
 * paired directly against a flat design text node.
 */
private fun unwrapTransparentTextButton(compose: ContainerNode): TextNode? {
    if (compose.role != ContainerRole.TEXT_BUTTON || compose.isOverlayOrScrollable) return null
    if (compose.style.background != IrValue.Absent || compose.style.border != IrValue.Absent) return null
    return filterVisualComposeNodes(compose.children).singleOrNull() as? TextNode
}

/** Returns `true` when [figma] is an icon leaf or a single-child container chain ending in an icon leaf. */
private fun isDesignIconTarget(figma: LayoutNode): Boolean =
    (figma is LeafNode && figma.kind == LeafKind.ICON) ||
        (figma is ContainerNode && reachesSingleIconLeaf(figma))

/**
 * Unwraps a transparent icon button (default touch-target wrapper with no visible background, border,
 * padding, or explicit size modifier) to its sole icon child when paired against a flat design icon
 * or an icon frame smaller than the button's touch target.
 */
private fun unwrapTransparentIconButton(
    compose: ContainerNode,
    figma: LayoutNode,
    matchHints: LayoutMatchHints
): LeafNode? {
    if (compose.role != ContainerRole.ICON_BUTTON || compose.isOverlayOrScrollable) return null
    if (compose.style.background != IrValue.Absent || compose.style.border != IrValue.Absent) return null
    if (!compose.padding.isAbsentOrZero()) return null
    if (compose.constraints.widthLocation != null || compose.constraints.heightLocation != null) return null
    val icon = filterVisualComposeNodes(compose.children).singleOrNull() as? LeafNode ?: return null
    if (icon.kind != LeafKind.ICON) return null
    if (figma is ContainerNode && !isSmallerThanTouchTarget(figma, compose, matchHints)) return null
    return icon
}

/**
 * Returns `true` when [figma] has known dimensions strictly smaller than [button]'s default touch-target
 * size on both axes, indicating the design draws only the icon box rather than the full touch target.
 */
private fun isSmallerThanTouchTarget(
    figma: ContainerNode,
    button: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    val touchW = button.constraints.horizontal.fixedDpOrNull() ?: return false
    val touchH = button.constraints.vertical.fixedDpOrNull() ?: return false
    val hint = matchHints.findDesignSection(figma)
    val figmaW = figma.constraints.horizontal.fixedDpOrNull() ?: hint?.widthDp ?: return false
    val figmaH = figma.constraints.vertical.fixedDpOrNull() ?: hint?.heightDp ?: return false
    return figmaW < touchW && figmaH < touchH
}

/**
 * Unwraps an undecorated, unsized container to its sole required icon child when every other sibling is optional or
 * has an empty branch. A design with one icon then shows the container without the optional children:
 * - In a stack, e.g. a `BadgedBox` with a conditional badge, the optional children can be anything.
 * - In a row or column, e.g. `Row { if (canEdit) Icon(...); Icon(...) }`, they must be icons too. Other content, such
 *   as a label, can be missing in the design, and the container is then kept.
 */
private fun unwrapSoleRequiredIcon(compose: ContainerNode): LeafNode? {
    if (compose.isOverlayOrScrollable) return null
    if (!compose.style.isUnset || !compose.padding.isAbsentOrZero()) return null
    if (compose.constraints != SizingConstraints()) return null
    val visual = filterVisualComposeNodes(compose.children)
    if (visual.size < 2) return null
    if (compose.direction.knownValue() != LayoutDirection.STACK && !visual.all(::showsOnlyIcon)) return null
    val required = visual.filterNot { it.mayBeHidden }
    val icon = required.singleOrNull() as? LeafNode ?: return null
    return if (icon.kind == LeafKind.ICON) icon else null
}

/** Returns `true` for an icon, and for a condition where each branch shows one icon or nothing. */
private fun showsOnlyIcon(node: LayoutNode): Boolean = when (node) {
    is LeafNode -> node.kind == LeafKind.ICON
    is ChoiceNode -> node.branches.all { branch ->
        branch.nodes.isEmpty() || (branch.nodes.singleOrNull() as? LeafNode)?.kind == LeafKind.ICON
    }
    else -> false
}

/**
 * Returns [text] as a filling text placed like the slot [box] places it, or `null` when the box is
 * not a plain slot that only takes the free width, e.g. `Box(Modifier.weight(1f), contentAlignment = Alignment.Center)`.
 *
 * @param box Slot box around [text].
 * @param text The box's only text.
 * @param padding The box's padding, which must be zero.
 * @return The text with the slot's width and alignment, or `null`.
 */
private fun textInWidthSlot(box: ContainerNode, text: TextNode, padding: PaddingValues): TextNode? {
    val slot = box.constraints
    if (!padding.isZero || box.direction.knownValue() != LayoutDirection.STACK) return null
    if (slot.vertical != IrValue.Absent || slot.aspectRatio != IrValue.Absent || slot.offset != IrValue.Absent) return null
    val fillsWidth = slot.weight is IrValue.Known || slot.horizontal.knownValue() is SizingRule.FILL
    if (!fillsWidth || text.constraints.horizontal != IrValue.Absent || text.constraints.weight != IrValue.Absent) return null
    // A `Box` keeps its horizontal placement in the counter alignment, e.g. `Alignment.Center` gives CENTER.
    val placement = box.alignment.counter.knownValue()?.toTextAlign() ?: return null
    // A one-line text that hugs its width is drawn where the slot puts it, whatever its own alignment.
    // A text that can wrap keeps its own alignment, so the slot's placement must agree with it.
    val textAlign = when {
        text.maxLines.knownValue() == 1 -> IrValue.Known(placement)
        text.textAlign.knownValue() == placement -> text.textAlign
        else -> return null
    }
    return text.copy(
        textAlign = textAlign,
        constraints = text.constraints.copy(horizontal = slot.horizontal, weight = slot.weight)
    )
}

/**
 * Unwraps undecorated, unpadded same-direction Compose `LAYOUT` containers whose only visual child
 * is a [RepeatNode] and whose spacing matches the parent container (for example a `Column(spacedBy(8.dp))`
 * wrapping `items.forEach { ... }` inside an outer `Column(spacedBy(8.dp))`), including inside direct
 * [ChoiceNode] branches, when [figma] does not already contain a matching undecorated same-direction
 * list container.
 */
internal fun foldComposeSameDirectionRepeatWrappers(
    container: ContainerNode,
    figma: ContainerNode,
    matchHints: LayoutMatchHints = LayoutMatchHints()
): ContainerNode {
    val direction = container.direction.knownValue() ?: return container
    if (direction != LayoutDirection.VERTICAL && direction != LayoutDirection.HORIZONTAL) return container
    // Keep the Compose wrapper when Figma also models an undecorated same-direction list container.
    if (figma.children.any { child ->
            child is ContainerNode &&
                child.direction.knownValue() == direction &&
                isNeutralInnerContainer(child, matchHints)
        }
    ) {
        return container
    }
    var changed = false
    fun unwrapLeafRepeat(node: LayoutNode): LayoutNode {
        val wrapper = node as? ContainerNode ?: return node
        val sole = filterVisualComposeNodes(wrapper.children).singleOrNull() as? RepeatNode ?: return node
        if (!isRedundantRepeatWrapper(wrapper, direction, container.spacing)) return node
        changed = true
        return sole.withOptionalityOf(wrapper)
    }
    val newChildren = container.children.map { child ->
        when (child) {
            is ContainerNode -> unwrapLeafRepeat(child)
            is ChoiceNode -> {
                var branchChanged = false
                val newBranches = child.branches.map { branch ->
                    val newNodes = branch.nodes.map { branchNode ->
                        val unwrapped = unwrapLeafRepeat(branchNode)
                        if (unwrapped !== branchNode) branchChanged = true
                        unwrapped
                    }
                    if (branchChanged) branch.copy(nodes = newNodes) else branch
                }
                if (branchChanged) child.copy(branches = newBranches) else child
            }
            else -> child
        }
    }
    return if (changed) container.copy(children = newChildren) else container
}

private fun isRedundantRepeatWrapper(
    wrapper: ContainerNode,
    parentDirection: LayoutDirection,
    parentSpacing: IrValue<Spacing>
): Boolean {
    if (wrapper.direction.knownValue() != parentDirection) return false
    if (wrapper.role != null && wrapper.role != ContainerRole.LAYOUT) return false
    if (wrapper.isOverlayOrScrollable || !wrapper.style.isUnset) return false
    if (!wrapper.padding.isAbsentOrZero() || wrapper.constraints != SizingConstraints()) return false
    return when (wrapper.spacing) {
        parentSpacing -> true
        IrValue.Absent if (parentSpacing == IrValue.Absent || parentSpacing == IrValue.Known(Spacing.Uniform(0f))) -> true
        else -> false
    }
}
