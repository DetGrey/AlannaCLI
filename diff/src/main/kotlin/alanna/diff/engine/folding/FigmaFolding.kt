package alanna.diff.engine.folding

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.GridLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.core.ir.orElse
import alanna.diff.engine.scoring.hasKnownText
import alanna.diff.shared.MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH
import alanna.diff.shared.MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH
import alanna.diff.shared.filterVisualComposeNodes
import alanna.diff.shared.isDividerNode
import alanna.diff.shared.mayBeHidden
import alanna.diff.shared.singleChildChain
import alanna.diff.shared.soleContentOf

private const val FOLDED_PADDING_UNKNOWN: String = "Folded wrapper padding is unknown"

/** Largest end padding of a text frame that does not move the text sideways. */
private const val MAX_TRAILING_TEXT_PADDING_DP: Float = 8f

/**
 * Normalizes a candidate Figma wrapper against a target Compose sibling during diffing:
 * unwraps unstyled single-child leaf/text wrappers when matching a Compose [TextNode] or [LeafNode],
 * and folds single-child structural `Container -> Container` wrappers when matching a flat Compose [ContainerNode].
 *
 * @param figma Candidate Figma [LayoutNode] from the enclosing container's children.
 * @param compose Candidate Compose [LayoutNode] being matched against [figma].
 * @param matchHints Optional design section hints confirming undecorated, non-clipping Figma frames.
 * @return Normalized Figma [LayoutNode] for matching, or [figma] unchanged.
 */
internal fun unwrapOrFoldFigmaWrapper(
    figma: LayoutNode,
    compose: LayoutNode,
    matchHints: LayoutMatchHints = LayoutMatchHints()
): LayoutNode = when (compose) {
    is TextNode, is LeafNode -> unwrapUnstyledFigmaLeafWrapper(figma, compose, matchHints)
    is ContainerNode -> projectNavigationRow(figma, compose, matchHints)
        ?: foldTabRowGroupAndDivider(figma, compose, matchHints)
        ?: foldSingleChildFigmaContainer(figma, compose, matchHints)
    else -> figma
}

/**
 * Compares a navigation row without adopting the device shell's total height.
 * The shell and its row retain their original paints and placement context.
 * Works for a top bar under a status band and for a bottom bar above a home indicator,
 * once the device layers have been pruned and the row is the shell's only child.
 * The shell's own padding is moved onto the row, since a Compose bar row holds both insets.
 *
 * @param figma Candidate design shell, e.g. a vertical `TopNavigation` frame.
 * @param compose Compose row marked as the same navigation region.
 * @param hints Compose navigation regions for the candidate.
 * @return The design row with the shell's paint, or `null` when the pattern does not apply.
 */
private fun projectNavigationRow(
    figma: LayoutNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode? {
    val shell = figma as? ContainerNode ?: return null
    val region = NavigationRegion.fromLabel(shell.name) ?: return null
    if (hints.compose.navigationRegion(compose) != region) return null
    if (shell.direction.knownValue() != LayoutDirection.VERTICAL ||
        compose.direction.knownValue() != LayoutDirection.HORIZONTAL
    ) return null
    val row = shell.children.singleOrNull() as? ContainerNode ?: return null
    if (row.direction.knownValue() != LayoutDirection.HORIZONTAL) return null
    if (shell.padding is IrValue.Unknown || shell.style.clipsContent || shell.constraints.offset != IrValue.Absent) return null
    val padding = projectedRowPadding(shell, row) ?: return null
    val background = row.style.background.orElse(shell.style.background)
    return row.copy(padding = padding, style = row.style.copy(background = background))
}

/**
 * Adds the shell's own inset to the row's padding, because one Compose row holds both.
 * A tab bar shell with `paddingTop = 8` around a row without padding becomes a row with 8dp top padding,
 * matching `Row(Modifier.padding(top = 8.dp))`.
 *
 * @param shell Design navigation shell whose only child is [row].
 * @param row The shell's row.
 * @return The combined padding, the row's own padding when the shell has none, or `null` when the
 * row's padding cannot be read.
 */
private fun projectedRowPadding(shell: ContainerNode, row: ContainerNode): IrValue<PaddingValues>? {
    if (shell.padding.isAbsentOrZero()) return row.padding
    if (row.padding is IrValue.Unknown) return null
    return row.padding.mergeWith(shell.padding)
}

/**
 * Unwraps a vertical Figma tab-row shell whose children are `[group, divider]` when compared
 * against a Material 3 tab row (`TabRow`, `PrimaryTabRow`, `ScrollableTabRow`, etc.), because
 * Material 3 draws the bottom divider automatically via its default `divider` slot.
 *
 * Keeps the outer shell's visual style, padding, and constraints while exposing the tab items
 * inside the undecorated group container so loops and tabs align directly.
 */
private fun foldTabRowGroupAndDivider(
    figma: LayoutNode,
    compose: ContainerNode,
    hints: LayoutMatchHints
): ContainerNode? {
    if (compose.role != ContainerRole.TAB_ROW) return null
    val shell = figma as? ContainerNode ?: return null
    if (shell.direction.knownValue() != LayoutDirection.VERTICAL) return null
    if (shell.children.size != 2) return null
    val group = shell.children[0] as? ContainerNode ?: return null
    if (!isDividerNode(shell.children[1])) return null
    if (group.children.isEmpty() || !isUnstyledContainer(group, hints) || !group.padding.isAbsentOrZero()) return null
    val groupDirection = group.direction.knownValue()
    if (groupDirection != null && groupDirection != LayoutDirection.HORIZONTAL) return null
    val effectiveAlignment = if (groupDirection == LayoutDirection.HORIZONTAL) {
        group.alignment
    } else {
        Alignment(
            primary = IrValue.Unknown("Tab group has no Auto Layout alignment"),
            counter = IrValue.Unknown("Tab group has no Auto Layout alignment")
        )
    }
    return shell.copy(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        alignment = effectiveAlignment,
        children = group.children
    )
}

/**
 * Unwraps up to [MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH] unstyled, zero-padded, non-overlay
 * single-child Figma container wrappers when matching against a bare Compose [TextNode] or
 * [LeafNode], exposing the inner leaf or text directly for R4 evaluation while leaving valid
 * `Container ↔ Container` pairs and styled/padded/clipping wrappers untouched.
 *
 * @param figma Candidate Figma [LayoutNode] from the enclosing container's children.
 * @param compose Candidate Compose [LayoutNode] being matched against [figma].
 * @param matchHints Optional design section hints confirming undecorated, non-clipping Figma frames.
 * @param allowOuterOverlay Permits the outermost wrapper at depth 0 to have `isOverlay = true` (used for overlay alignment).
 * @return The unwrapped inner [TextNode] or [LeafNode] when compatible, or [figma] unchanged.
 */
internal fun unwrapUnstyledFigmaLeafWrapper(
    figma: LayoutNode,
    compose: LayoutNode,
    matchHints: LayoutMatchHints = LayoutMatchHints(),
    allowOuterOverlay: Boolean = false
): LayoutNode {
    if (compose !is TextNode && compose !is LeafNode) return figma
    if (figma !is ContainerNode) return figma

    val allowOpticalIconPadding = compose is LeafNode && compose.kind == LeafKind.ICON
    val allowTrailingTextPadding = compose is TextNode
    val maxDepth = if (allowOpticalIconPadding) MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH else MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH
    var current: LayoutNode = figma
    var innermostFrame: ContainerNode = figma
    var depth = 0
    while (depth < maxDepth &&
        current is ContainerNode &&
        isUnstyledSingleChildLeafWrapper(
            container = current,
            matchHints = matchHints,
            allowOverlay = allowOuterOverlay && depth == 0,
            allowOpticalIconPadding = allowOpticalIconPadding,
            allowTrailingTextPadding = allowTrailingTextPadding
        )
    ) {
        innermostFrame = current
        current = current.children.single()
        depth++
    }
    if (compose is TextNode && current is TextNode) return current
    if (compose is LeafNode && current is LeafNode) {
        return resolveUnwrappedLeaf(current, figma, innermostFrame, depth, compose, matchHints)
    }
    if (compose is LeafNode && compose.kind == LeafKind.GENERIC &&
        figma.direction is IrValue.Unknown && figma.children.size == 1
    ) {
        val soleChild = figma.children.single()
        if (soleChild is LeafNode && soleChild.kind == LeafKind.GENERIC) {
            return adoptOuterBoxSize(soleChild, figma, matchHints, useFrameSizing = true)
        }
    }
    return figma
}

/**
 * Adopts the surrounding icon or generic frame size onto an unwrapped [leaf]. Deep icon wrapper
 * chains (depth > 2) use [innermostFrame] so outer touch-target wrappers do not replace the icon size.
 */
private fun resolveUnwrappedLeaf(
    leaf: LeafNode,
    outerFrame: ContainerNode,
    innermostFrame: ContainerNode,
    depth: Int,
    compose: LeafNode,
    matchHints: LayoutMatchHints
): LeafNode = when {
    // The frame around a symbol says how large the button is, not the icon.
    isSymbolIcon(leaf) -> leaf
    leaf.kind == LeafKind.ICON -> {
        val sizeFrame = if (depth > MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH) innermostFrame else outerFrame
        adoptOuterBoxSize(leaf, sizeFrame, matchHints, useFrameSizing = false)
    }
    compose.kind == LeafKind.GENERIC && leaf.kind == LeafKind.GENERIC ->
        adoptOuterBoxSize(leaf, outerFrame, matchHints, useFrameSizing = true)
    else -> leaf
}

/**
 * Returns `true` when [container] is a neutral single-child Figma wrapper with optional overlay
 * exemption at depth 0, no scrollability, absent or zero edge padding, and either confirmed
 * undecorated/non-clipping metadata in [matchHints] or default visual style when hints are absent.
 *
 * @param container Figma container node inspected for wrapper unwrapping.
 * @param matchHints Layout match hints carrying `isUndecoratedFrame` metadata per Figma node ID.
 * @param allowOverlay When `true`, allows `container.isOverlay` on this hop.
 * @return `true` if [container] adds no styling, clipping, padding, or sibling structure.
 */
private fun isUnstyledSingleChildLeafWrapper(
    container: ContainerNode,
    matchHints: LayoutMatchHints,
    allowOverlay: Boolean = false,
    allowOpticalIconPadding: Boolean = false,
    allowTrailingTextPadding: Boolean = false
): Boolean {
    if ((!allowOverlay && container.isOverlay) || container.isScrollable || container.children.size != 1) return false
    val hasValidPadding = when {
        allowOpticalIconPadding -> hasZeroOrOpticalIconPadding(container.padding)
        allowTrailingTextPadding -> hasZeroOrTrailingTextPadding(container.padding)
        else -> container.padding.isAbsentOrZero()
    }
    if (!hasValidPadding) return false
    // An icon frame can keep the corner radius of the button's pressed state without drawing anything itself.
    return isUnstyledContainer(container, matchHints) ||
        (allowOpticalIconPadding && isInvisibleStaticContainer(container, matchHints))
}

/**
 * Returns `true` when [padding] around a text is `Absent` or one of two insets that do not move
 * the text sideways:
 * - a small trailing (`END`) inset (at most [MAX_TRAILING_TEXT_PADDING_DP]) with zero `START`/`TOP`/`BOTTOM` padding;
 * - equal top and bottom padding with zero side padding, e.g. a label frame with 11dp above and
 *   below its text. The text stays centred in the frame, as in a centred Compose row.
 */
private fun hasZeroOrTrailingTextPadding(padding: IrValue<PaddingValues>): Boolean {
    if (padding == IrValue.Absent) return true
    val known = (padding as? IrValue.Known)?.value ?: return false
    val top = known.effectiveDp(PaddingEdge.TOP).knownValue() ?: return false
    val bottom = known.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: return false
    val start = known.effectiveDp(PaddingEdge.START).knownValue() ?: return false
    val end = known.effectiveDp(PaddingEdge.END).knownValue() ?: return false
    if (start == 0f && end == 0f && top == bottom) return true
    return top == 0f && bottom == 0f && start == 0f && end in 0f..MAX_TRAILING_TEXT_PADDING_DP
}

/**
 * Folds up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] single-child structural `Container -> Container`
 * Figma wrapper layers during diffing when [compose] is a flat container whose direction or
 * expanded children fit the folded layout better, while preserving 1:1 matching whenever [compose]
 * itself uses two nested containers (for example `Card { Row { ... } }`).
 *
 * Each layer is folded into the next by the first rule in [FIGMA_FOLD_RULES] that applies. Whether the result
 * is used is decided afterwards, see [fitsComposeBetter].
 *
 * @param figma Candidate Figma [LayoutNode] being paired with [compose].
 * @param compose Target Compose [LayoutNode].
 * @param matchHints Design section hints confirming undecorated frames and shadow layers.
 * @return Folded Figma [ContainerNode] when folding improves compatibility, or [figma] unchanged.
 */
internal fun foldSingleChildFigmaContainer(
    figma: LayoutNode,
    compose: LayoutNode,
    matchHints: LayoutMatchHints = LayoutMatchHints()
): LayoutNode {
    if (figma !is ContainerNode || compose !is ContainerNode || figma.children.size != 1) {
        return figma
    }
    // Preserve 2-layer Figma <-> Compose pairs when Compose keeps two distinct layers after Compose folding.
    // An edge divider that the design draws as a stroke is not a layer, e.g. `Column { Row(); HorizontalDivider() }`.
    val effectiveCompose = foldSingleChildComposeContainer(foldEdgeDividerIntoBorder(compose, figma), figma, matchHints)
        as? ContainerNode ?: compose
    val visualCompose = filterVisualComposeNodes(effectiveCompose.children)
    if (visualCompose.size == 1 && visualCompose.single() is ContainerNode) {
        return figma
    }

    if (holdsOnlyLoopItem(figma, effectiveCompose, matchHints)) return figma
    if (leavesOutOptionalSibling(figma, visualCompose, effectiveCompose)) return figma

    val context = FigmaFoldContext(effectiveCompose, matchHints)
    // The unfolded frame comes first, followed by one result for each folded layer.
    val fold = generateSequence(FigmaFold(figma)) { nextFigmaFold(it, context) }
        .take(MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH + 1)
        .last()
    return if (fold.container !== figma && fitsComposeBetter(fold, figma, effectiveCompose, matchHints)) fold.container else figma
}

/**
 * Returns `true` when [figma] is a plain list frame that shows a single item, and [compose] draws its items in a
 * loop, e.g. `Column { items.forEach { Card { ... } } }`. The frame and the item are then two separate layers, just
 * as when the design shows several items, so the frame must not be folded into the item.
 *
 * This requires that the design item and the loop's item both paint something, such as a card, and have the same
 * direction. When [compose] itself paints or has padding, it may be the item, so the frame can still be folded.
 *
 * @param figma Design frame that could be folded into its child.
 * @param compose Compose container after its own folding.
 * @param matchHints Design section hints confirming undecorated frames.
 */
private fun holdsOnlyLoopItem(figma: ContainerNode, compose: ContainerNode, matchHints: LayoutMatchHints): Boolean {
    val item = figma.children.singleOrNull() as? ContainerNode ?: return false
    val loop = filterVisualComposeNodes(compose.children).singleOrNull() as? RepeatNode ?: return false
    val template = filterVisualComposeNodes(loop.nodes).singleOrNull() as? ContainerNode ?: return false
    if (!isNeutralInnerContainer(figma, matchHints)) return false
    if (!compose.style.isUnset || !compose.padding.isAbsentOrZero()) return false
    return !item.style.isUnset && !template.style.isUnset && item.direction == template.direction
}

/**
 * Returns `true` when the design shows a layout without the parts the code only shows sometimes, e.g.
 * `Row { Column { ... }; if (count > 0) Badge() }` drawn as a row with only the column. The row and the column are
 * then two separate layers, just as when the design shows the optional part. This concerns components such as
 * `ListItem`. A plain layout has already been folded into its shown child by [foldSingleChildComposeContainer].
 *
 * @param figma Design frame with one child.
 * @param visualCompose Visible children of [compose].
 * @param compose Compose container after its own folding.
 */
private fun leavesOutOptionalSibling(
    figma: ContainerNode,
    visualCompose: List<LayoutNode>,
    compose: ContainerNode
): Boolean {
    if (visualCompose.size < 2 || figma.direction != compose.direction) return false
    val shown = figma.children.single() as? ContainerNode ?: return false
    val required = visualCompose.filterNot { it.mayBeHidden }.singleOrNull() as? ContainerNode ?: return false
    return shown.direction == required.direction && shown.direction != figma.direction
}

/**
 * What the design fold rules compare with.
 *
 * @property compose Compose container paired with the outermost design frame, after its own folding.
 * @property matchHints Design section hints confirming undecorated frames and shadow layers.
 */
private class FigmaFoldContext(val compose: ContainerNode, val matchHints: LayoutMatchHints)

/**
 * A design frame with the layers folded into it so far.
 *
 * @property container The frame after folding.
 * @property foldedPaddedInner `true` when an inner frame with padding was folded in, see [PaddedStateLayer].
 * @property foldedPaddedOuter `true` when padding from an outer frame was moved inwards, see [StyledInnerComponent].
 * @property outerHadNoOwnPadding `true` when all padding on [container] comes from an outer frame.
 */
private data class FigmaFold(
    val container: ContainerNode,
    val foldedPaddedInner: Boolean = false,
    val foldedPaddedOuter: Boolean = false,
    val outerHadNoOwnPadding: Boolean = false
)

/**
 * One pattern where a design frame and its only child frame are drawn as one layer.
 */
private fun interface FigmaFoldRule {
    /**
     * Folds [inner] and the frame around it into one.
     *
     * @param outer The frame, with the layers folded into it so far.
     * @param inner Its only child, without design shadow layers.
     * @param context The Compose container and the design hints.
     * @return The folded frame, or `null` when the pattern does not apply.
     */
    fun fold(outer: FigmaFold, inner: ContainerNode, context: FigmaFoldContext): FigmaFold?
}

/**
 * The design patterns in the order they are tried. The first rule that applies is used. The order matters:
 * a frame without padding or style can match all of them. Add a new pattern as a rule here.
 */
private val FIGMA_FOLD_RULES: List<FigmaFoldRule> = listOf(
    NeutralInnerFrame,
    PaddedStateLayer,
    StyledInnerComponent
)

/**
 * An inner frame without style or padding, e.g. a painted card whose only child is a plain `Content` frame.
 * The card takes over the frame's direction, spacing and children.
 */
private object NeutralInnerFrame : FigmaFoldRule {
    override fun fold(outer: FigmaFold, inner: ContainerNode, context: FigmaFoldContext): FigmaFold? {
        if (!isNeutralInnerContainer(inner, context.matchHints)) return null
        return outer.copy(container = foldFrameInto(outer.container, inner, context.matchHints))
    }
}

/**
 * An inner frame that draws nothing but holds the component's padding, e.g. the `State-layer` frame in a Design Kit
 * button. It applies when the outer frame has no padding of its own, or when its padding comes from an earlier state
 * layer. The padding of two such layers is added together, e.g. 8dp + 8dp at the sides of a chip is 16dp.
 */
private object PaddedStateLayer : FigmaFoldRule {
    override fun fold(outer: FigmaFold, inner: ContainerNode, context: FigmaFoldContext): FigmaFold? {
        if (!isInvisibleStaticContainer(inner, context.matchHints)) return null
        val padding = outer.container.padding
        val hasNoOwnPadding = padding.isAbsentOrZero() || outer.outerHadNoOwnPadding
        if (!hasNoOwnPadding && !outer.foldedPaddedInner) return null
        return outer.copy(
            container = foldFrameInto(outer.container, inner, context.matchHints),
            foldedPaddedInner = true,
            outerHadNoOwnPadding = false
        )
    }
}

/**
 * An outer frame without style around a component, e.g. a `SearchBarWrapper` with 16dp side padding around a
 * painted `SearchBar`. The component is kept, and the wrapper's padding and size are added to it.
 */
private object StyledInnerComponent : FigmaFoldRule {
    override fun fold(outer: FigmaFold, inner: ContainerNode, context: FigmaFoldContext): FigmaFold? {
        val wrapper = outer.container
        val isStructuralWrapper = isNeutralInnerContainer(wrapper, context.matchHints) ||
            isPaddedOuterAroundStyledComponent(wrapper, inner, context.compose, context.matchHints)
        if (!isStructuralWrapper || inner.isOverlayOrScrollable) return null
        val promoted = inner.copy(
            padding = wrapper.padding.mergeWith(inner.padding, FOLDED_PADDING_UNKNOWN),
            children = stripChildDesignShadowLayers(inner.children, context.matchHints),
            constraints = mergeFoldedWrapperConstraints(outer = wrapper.constraints, inner = inner.constraints)
        )
        if (wrapper.padding.isAbsentOrZero()) return outer.copy(container = promoted)
        return outer.copy(
            container = promoted,
            foldedPaddedOuter = true,
            outerHadNoOwnPadding = inner.padding.isAbsentOrZero()
        )
    }
}

/**
 * Folds the only child frame of [fold] with the first rule that applies, or returns `null` when there is no
 * such child or no rule applies.
 */
private fun nextFigmaFold(fold: FigmaFold, context: FigmaFoldContext): FigmaFold? {
    val child = fold.container.children.singleOrNull() as? ContainerNode ?: return null
    val inner = stripDesignShadowLayers(child, context.matchHints)
    if (inner.direction !is IrValue.Known && !isFrameOfFreeLayers(inner, context.compose)) return null
    return FIGMA_FOLD_RULES.firstNotNullOfOrNull { rule -> rule.fold(fold, inner, context) }
}

/**
 * Returns `true` for a design frame without Auto Layout whose layers the code puts in one box. For example, a map
 * area `Content > Map > [markers, panel, button]` is written as `Box { Markers(); Panel(); Button() }`. Such a frame
 * has no direction, but its layers are on top of each other just like the children of the box.
 *
 * @param frame The only child frame of a design container.
 * @param compose Compose container that the design container is compared with.
 */
private fun isFrameOfFreeLayers(frame: ContainerNode, compose: ContainerNode): Boolean =
    frame.children.size > 1 &&
        compose.direction.knownValue() == LayoutDirection.STACK &&
        filterVisualComposeNodes(compose.children).size > 1

/**
 * Returns `true` when the folded design fits the Compose container better than the original frame, in one of
 * three ways:
 * - The folded frame has the direction of the Compose container and the original does not.
 * - Folding shows several children, and Compose has several children or a loop.
 * - Folding a padded state layer shows one text or leaf, also inside frames that draw nothing, and Compose also
 *   holds one, e.g. a button's label. Compose may also hold icons beside that label, see [holdsSameLabel].
 *
 * @param fold Result of folding [original].
 * @param original Design frame before folding.
 * @param compose Compose container after its own folding.
 * @param matchHints Design hints confirming frames that draw nothing.
 */
private fun fitsComposeBetter(
    fold: FigmaFold,
    original: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    val composeDirection = compose.direction.knownValue()
    val directionImproved = composeDirection != null &&
        original.direction.knownValue() != composeDirection &&
        fold.container.direction.knownValue() == composeDirection
    // A padded outer wrapper only folds when the promoted inner container actually improves the
    // direction match (e.g. VERTICAL SearchBarWrapper -> HORIZONTAL SearchBar), so two-layer
    // containers such as ExposedDropdownMenuBox (STACK) stay intact.
    if (directionImproved || fold.foldedPaddedOuter) return directionImproved

    val children = fold.container.children
    val visualCompose = filterVisualComposeNodes(compose.children)
    val childrenExpanded = children.size > 1 && (visualCompose.size > 1 || visualCompose.any { it is RepeatNode })
    // Only expose a single leaf/text child when folding a padded state-layer (e.g. Button -> State-layer -> Text);
    // zero-padded icon wrappers are handled directly by child leaf unwrapping without altering button alignment.
    val leafChildExposed = fold.foldedPaddedInner &&
        holdsOneLeafOrText(children, matchHints) &&
        (isSingleLeafOrText(visualCompose) || holdsSameLabel(children, visualCompose))
    return childrenExpanded || leafChildExposed
}

/**
 * Returns `true` when [layers] is one text or leaf, also inside a chain of one-child frames that draw nothing. A
 * painted frame in the chain is visible, so it is a layer of its own.
 */
private fun holdsOneLeafOrText(layers: List<LayoutNode>, matchHints: LayoutMatchHints): Boolean {
    val layer = layers.singleOrNull() ?: return false
    if (soleContentOf(layer) is ContainerNode) return false
    return singleChildChain(layer).filterIsInstance<ContainerNode>().all { isInvisibleStaticContainer(it, matchHints) }
}

/**
 * Returns `true` when the only layer is a label and the code has the same label beside its icons, e.g.
 * `Icon(); Text("Free")` against a chip whose design state shows only `Free`. A label that is only known when the app
 * runs also counts.
 *
 * @param layers The only layer of the folded design frame, see [holdsOneLeafOrText].
 * @param nodes Compose children.
 */
private fun holdsSameLabel(layers: List<LayoutNode>, nodes: List<LayoutNode>): Boolean {
    val label = soleContentOf(layers.single()) as? TextNode ?: return false
    val text = nodes.singleOrNull { it is TextNode } as? TextNode ?: return false
    return nodes.all { it is TextNode || it is LeafNode } && (!hasKnownText(text) || label.text.trim() == text.text.trim())
}

/** Returns `true` when [nodes] is exactly one node that is not a container. */
private fun isSingleLeafOrText(nodes: List<LayoutNode>): Boolean = nodes.size == 1 && nodes.single() !is ContainerNode

/**
 * Folds the unstyled frame [inner] into the frame around it. The outer frame keeps its style and size and
 * takes the inner frame's direction, spacing and children. Padding is added together.
 */
private fun foldFrameInto(outer: ContainerNode, inner: ContainerNode, matchHints: LayoutMatchHints): ContainerNode =
    outer.copy(
        direction = inner.direction,
        spacing = inner.spacing,
        padding = outer.padding.mergeWith(inner.padding, FOLDED_PADDING_UNKNOWN),
        // An inner frame with the default alignment does not say where its content is placed.
        alignment = if (inner.alignment == Alignment()) outer.alignment else inner.alignment,
        children = stripChildDesignShadowLayers(inner.children, matchHints),
        spacingLocations = inner.spacingLocations,
        flow = inner.flow,
        grid = inner.grid
    )

/**
 * Returns `true` when [outer] is an undecorated padded wrapper frame (such as a `SearchBarWrapper`
 * with horizontal/all-side insets) around a styled inner component [inner], paired with a Compose
 * component carrying padding itself. Pure one-sided main-axis margin frames (such as `paddingTop`
 * alone) are excluded so sibling gap folding handles them instead.
 */
private fun isPaddedOuterAroundStyledComponent(
    outer: ContainerNode,
    inner: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (!isUnstyledStaticContainer(outer, matchHints)) return false
    if (inner.style.isUnset) return false
    if (compose.padding.isAbsentOrZero()) return false
    val padding = outer.padding.knownValue() ?: return false
    val crossEdges = LayoutAxis.of(outer.direction.knownValue())?.opposite?.edges ?: PaddingEdge.entries
    return crossEdges.any { (padding.effectiveDp(it).knownValue() ?: 0f) > 0f }
}

/**
 * Merges sizing and layout constraints when folding a neutral outer Figma wrapper into its inner
 * container, preserving concrete outer placement while promoting inner `FIXED` bounds over wrapper `HUG`.
 * The aspect ratio and offset come from the inner container first, and all other fields from the wrapper first.
 *
 * @param outer Constraints on the outer neutral Figma wrapper.
 * @param inner Constraints on the inner Figma container being promoted.
 * @return Combined [SizingConstraints] for diff evaluation.
 */
private fun mergeFoldedWrapperConstraints(
    outer: SizingConstraints,
    inner: SizingConstraints
): SizingConstraints = outer.orElse(inner).copy(
    horizontal = mergeFoldedAxis(outer.horizontal, inner.horizontal),
    vertical = mergeFoldedAxis(outer.vertical, inner.vertical),
    aspectRatio = inner.aspectRatio.orElse(outer.aspectRatio),
    offset = inner.offset.orElse(outer.offset)
)

/**
 * Combines sizing rules for one axis across a folded outer/inner Figma container pair.
 *
 * @param outer Axis constraint on the outer neutral wrapper.
 * @param inner Axis constraint on the inner container.
 * @return Effective [IrValue] sizing rule after folding.
 */
private fun mergeFoldedAxis(
    outer: IrValue<SizingRule>,
    inner: IrValue<SizingRule>
): IrValue<SizingRule> = when {
    outer.knownValue() == SizingRule.HUG && inner.knownValue() is SizingRule.FIXED -> inner
    else -> outer.orElse(inner)
}

/**
 * Flattens perpendicular grid row/column frames inside [figma] into a single list of cells when
 * paired with a Compose `LAZY_GRID` container, recording the observed span count and cross-axis
 * spacing in `figma.grid`.
 *
 * Equal-column distribution `weight` on cells inside the flattened rows is cleared because a lazy
 * grid distributes cell size across its columns/rows without child `Modifier.weight`.
 */
internal fun flattenFigmaGridRows(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (figma.grid != null || compose.role != ContainerRole.LAZY_GRID || compose.grid == null) return figma
    val gridDir = compose.direction.knownValue() ?: return figma
    if ((gridDir != LayoutDirection.VERTICAL && gridDir != LayoutDirection.HORIZONTAL) ||
        figma.direction.knownValue() != gridDir
    ) return figma

    val rows = figma.children.map { it as? ContainerNode ?: return figma }
    val rowDir = if (gridDir == LayoutDirection.VERTICAL) LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
    if (!isConsistentGridRowList(rows, rowDir, matchHints)) return figma

    val fullRowSize = rows.first().children.size
    val crossSpacing = extractGridRowSpacing(rows)
    val flattenedCells = rows.flatMap { row -> row.children.map(::clearGridCellWeight) }
    return figma.copy(
        children = flattenedCells,
        grid = GridLayout(spanCount = IrValue.Known(fullRowSize), crossAxisSpacing = crossSpacing)
    )
}

/**
 * Returns `true` when [rows] are lines of one grid: each draws nothing, has the direction [rowDir] and holds equally
 * many cells. The last line may hold fewer.
 */
internal fun isConsistentGridRowList(
    rows: List<ContainerNode>,
    rowDir: LayoutDirection,
    matchHints: LayoutMatchHints
): Boolean {
    if (rows.isEmpty()) return false
    val allNeutralRows = rows.all { row ->
        row.direction.knownValue() == rowDir &&
            row.children.isNotEmpty() &&
            row.padding.isAbsentOrZero() &&
            isNeutralInnerContainer(row, matchHints)
    }
    if (!allNeutralRows) return false
    val fullRowSize = rows.first().children.size
    if (rows.size == 1 && fullRowSize < 2) return false
    return rows.dropLast(1).all { it.children.size == fullRowSize } &&
        rows.last().children.size in 1..fullRowSize
}

/** Reads the gap between the cells of [rows], which is unknown when it differs from line to line. */
internal fun extractGridRowSpacing(rows: List<ContainerNode>): IrValue<Spacing> {
    val multiChildRows = rows.filter { it.children.size >= 2 }
    if (multiChildRows.isEmpty()) return IrValue.Absent
    val spacings = multiChildRows.map { it.spacing }
    val firstKnown = spacings.firstOrNull()?.knownValue() ?: return IrValue.Unknown("Grid row spacing is unknown")
    val firstDp = firstKnown.gapDp(0).knownValue() ?: return IrValue.Unknown("Grid row spacing is unknown")
    val consistent = spacings.all { sp ->
        val dp = sp.knownValue()?.gapDp(0)?.knownValue() ?: return@all false
        kotlin.math.abs(dp - firstDp) <= 1f
    }
    return if (consistent) IrValue.Known(firstKnown) else IrValue.Unknown("Grid rows have inconsistent cross-axis spacing")
}

private fun clearGridCellWeight(cell: LayoutNode): LayoutNode =
    if (cell.constraints.weight == IrValue.Absent) {
        cell
    } else {
        when (cell) {
            is ContainerNode -> cell.copy(constraints = cell.constraints.copy(weight = IrValue.Absent))
            is TextNode -> cell.copy(constraints = cell.constraints.copy(weight = IrValue.Absent))
            is LeafNode -> cell.copy(constraints = cell.constraints.copy(weight = IrValue.Absent))
            is ChoiceNode -> cell.copy(constraints = cell.constraints.copy(weight = IrValue.Absent))
            is RepeatNode -> cell.copy(constraints = cell.constraints.copy(weight = IrValue.Absent))
        }
    }
