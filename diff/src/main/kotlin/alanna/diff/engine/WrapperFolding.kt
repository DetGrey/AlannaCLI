package alanna.diff.engine

import alanna.core.ir.Alignment
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.isAbsentOrZero
import alanna.core.ir.mergeWith
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import kotlin.math.abs

private const val MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH: Int = 2
private const val MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH: Int = 2
private const val MAX_OPTICAL_ICON_PADDING_DP: Float = 6f

/** Returns true when [node] is a container whose only child is a divider leaf. */
internal fun isPureDividerWrapper(node: LayoutNode): Boolean {
    val container = node as? ContainerNode ?: return false
    val sole = container.children.singleOrNull() as? LeafNode ?: return false
    return sole.kind == LeafKind.DIVIDER
}

/** Returns true when [node] is a divider leaf or a container wrapping only a divider leaf. */
internal fun isDividerNode(node: LayoutNode): Boolean =
    (node is LeafNode && node.kind == LeafKind.DIVIDER) || isPureDividerWrapper(node)

/**
 * Folds single-child undecorated Compose `STACK` wrappers that only add main-axis padding around a
 * [TextNode] (for example `Text(Modifier.padding(top = 4.dp))` inside a `Column`) into the parent
 * container's [Spacing], exposing the bare [TextNode] for direct text-to-text pairing while still
 * validating the effective gap between siblings.
 *
 * Outer edge margins (such as `top` on the first child or `bottom` on the last child) are left
 * untouched so they are not silently dropped.
 */
internal fun foldComposeTextMainAxisMargins(container: ContainerNode): ContainerNode {
    val direction = container.direction.knownValue() ?: return container
    if (direction != LayoutDirection.VERTICAL && direction != LayoutDirection.HORIZONTAL) return container
    if (container.children.size < 2 || container.spacing is IrValue.Unknown) return container
    if (container.children.any { it is RepeatNode }) return container
    val baseGaps: MutableList<Float?> = when (val spacing = container.spacing) {
        IrValue.Absent -> MutableList(container.children.size - 1) { null }
        is IrValue.Known -> when (val s = spacing.value) {
            is Spacing.Uniform -> MutableList(container.children.size - 1) { s.valueDp }
            is Spacing.Variable -> {
                if (s.valuesDp.size != container.children.size - 1) return container
                s.valuesDp.toMutableList()
            }
            else -> return container
        }
        is IrValue.Unknown -> return container
    }
    val (leadEdge, trailEdge, crossEdges) = if (direction == LayoutDirection.VERTICAL) {
        Triple(PaddingEdge.TOP, PaddingEdge.BOTTOM, listOf(PaddingEdge.START, PaddingEdge.END))
    } else {
        Triple(PaddingEdge.START, PaddingEdge.END, listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM))
    }
    var changed = false
    val newChildren = container.children.toMutableList()
    for ((index, child) in container.children.withIndex()) {
        val wrapper = child as? ContainerNode ?: continue
        if (wrapper.direction.knownValue() != LayoutDirection.STACK) continue
        if (wrapper.role != null && wrapper.role != ContainerRole.LAYOUT) continue
        if (wrapper.isOverlay || wrapper.isScrollable || wrapper.style != StyleProperties()) continue
        if (wrapper.constraints != SizingConstraints()) continue
        val text = wrapper.children.singleOrNull() as? TextNode ?: continue
        val padding = wrapper.padding.knownValue() ?: continue
        if (crossEdges.any { (padding.effectiveDp(it).knownValue() ?: return container) != 0f }) continue
        val leadDp = padding.effectiveDp(leadEdge).knownValue() ?: continue
        val trailDp = padding.effectiveDp(trailEdge).knownValue() ?: continue
        if (leadDp == 0f && trailDp == 0f) continue
        if ((leadDp > 0f && index == 0) || (trailDp > 0f && index == container.children.lastIndex)) continue
        if (leadDp > 0f) baseGaps[index - 1] = (baseGaps[index - 1] ?: 0f) + leadDp
        if (trailDp > 0f) baseGaps[index] = (baseGaps[index] ?: 0f) + trailDp
        newChildren[index] = text
        changed = true
    }
    if (!changed) return container
    val firstGap = baseGaps.first()
    val newSpacing: Spacing = if (firstGap != null && baseGaps.all { it != null && abs(it - firstGap) < 0.001f }) {
        Spacing.Uniform(firstGap)
    } else {
        Spacing.Variable(baseGaps)
    }
    return container.copy(children = newChildren, spacing = IrValue.Known(newSpacing))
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
        return sole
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
    if (wrapper.isOverlay || wrapper.isScrollable || wrapper.style != StyleProperties()) return false
    if (!wrapper.padding.isAbsentOrZero() || wrapper.constraints != SizingConstraints()) return false
    return when (wrapper.spacing) {
        parentSpacing -> true
        IrValue.Absent if (parentSpacing == IrValue.Absent || parentSpacing == IrValue.Known(Spacing.Uniform(0f))) -> true
        else -> false
    }
}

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
        ?: foldTabRowGroupAndDivider(figma, compose)
        ?: foldSingleChildFigmaContainer(figma, compose, matchHints)
    else -> figma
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
    compose: ContainerNode
): ContainerNode? {
    if (compose.role != ContainerRole.TAB_ROW) return null
    val shell = figma as? ContainerNode ?: return null
    if (shell.direction.knownValue() != LayoutDirection.VERTICAL) return null
    if (shell.children.size != 2) return null
    val group = shell.children[0] as? ContainerNode ?: return null
    if (!isDividerNode(shell.children[1])) return null
    if (group.children.isEmpty() || group.style != StyleProperties() || !group.padding.isAbsentOrZero()) return null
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
    val background = if (row.style.background == IrValue.Absent) shell.style.background else row.style.background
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
    val shellInset = shell.padding.knownValue()
    if (shellInset == null || shellInset.isZero) return row.padding
    return when (val rowPadding = row.padding) {
        is IrValue.Unknown -> null
        IrValue.Absent -> IrValue.Known(shellInset)
        is IrValue.Known -> IrValue.Known(rowPadding.value + shellInset)
    }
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
    var current: LayoutNode = figma
    var depth = 0
    while (depth < MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH &&
        current is ContainerNode &&
        isUnstyledSingleChildLeafWrapper(
            container = current,
            matchHints = matchHints,
            allowOverlay = allowOuterOverlay && depth == 0,
            allowOpticalIconPadding = allowOpticalIconPadding,
            allowTrailingTextPadding = allowTrailingTextPadding
        )
    ) {
        current = current.children.single()
        depth++
    }
    if (compose is TextNode && current is TextNode) return current
    if (compose is LeafNode && current is LeafNode) {
        return when {
            current.kind == LeafKind.ICON -> adoptOuterIconBoxSize(current, figma, matchHints)
            compose.kind == LeafKind.GENERIC && current.kind == LeafKind.GENERIC ->
                adoptOuterGenericBoxSize(current, figma, matchHints)
            else -> current
        }
    }
    if (compose is LeafNode && compose.kind == LeafKind.GENERIC &&
        figma.direction is IrValue.Unknown && figma.children.size == 1
    ) {
        val soleChild = figma.children.single()
        if (soleChild is LeafNode && soleChild.kind == LeafKind.GENERIC) {
            return adoptOuterGenericBoxSize(soleChild, figma, matchHints)
        }
    }
    return figma
}

/**
 * Normalizes an undecorated `HUG` Figma icon frame with small optical padding (`<= 6dp`) into an
 * unpadded `FIXED` container using its outer `DesignSectionHints` bounds when paired with a Compose
 * `Box(FIXED) { Icon/Image }` wrapper, so the intended icon box size (for example `24x24dp`) is
 * compared directly without optical-padding false positives.
 *
 * @param figma Folded Figma container candidate.
 * @param compose Folded Compose container candidate.
 * @param matchHints Design section hints providing outer `widthDp`/`heightDp` and undecorated flags.
 * @return Normalized Figma [ContainerNode] when both sides form an icon-box pair, or [figma] unchanged.
 */
internal fun normalizeFigmaIconBoxContainer(
    figma: ContainerNode,
    compose: ContainerNode,
    matchHints: LayoutMatchHints
): ContainerNode {
    if (figma.isOverlay || figma.isScrollable || figma.children.size != 1) return figma
    if (figma.constraints.horizontal.knownValue() != SizingRule.HUG ||
        figma.constraints.vertical.knownValue() != SizingRule.HUG
    ) return figma
    if (!hasZeroOrOpticalIconPadding(figma.padding)) return figma
    val hint = matchHints.findDesignSection(figma) ?: return figma
    if (!hint.isUndecoratedFrame || hint.widthDp == null || hint.heightDp == null) return figma
    if (!reachesSingleIconLeaf(figma)) return figma

    if (compose.isOverlay || compose.isScrollable) return figma
    if (compose.direction.knownValue() != LayoutDirection.STACK || compose.style != StyleProperties()) return figma
    if (!compose.padding.isAbsentOrZero()) return figma
    if (compose.constraints.horizontal.knownValue() !is SizingRule.FIXED ||
        compose.constraints.vertical.knownValue() !is SizingRule.FIXED
    ) return figma
    val composeChild = filterVisualComposeNodes(compose.children).singleOrNull() as? LeafNode ?: return figma
    if (composeChild.kind != LeafKind.ICON && composeChild.kind != LeafKind.IMAGE) return figma

    return figma.copy(
        padding = IrValue.Known(PaddingValues()),
        alignment = alignmentFromIconPadding(figma),
        constraints = figma.constraints.copy(
            horizontal = IrValue.Known(SizingRule.FIXED(hint.widthDp!!)),
            vertical = IrValue.Known(SizingRule.FIXED(hint.heightDp!!))
        )
    )
}

/**
 * Returns the alignment that places the icon where [figma]'s padding put it, once that padding is
 * folded into a fixed size. Equal padding on both sides of an axis centres the icon on that axis,
 * e.g. 2dp on every side of a 20dp icon in a 24dp frame. Any other axis keeps its alignment.
 *
 * @param figma Icon frame before its padding is removed.
 * @return [figma]'s alignment with `CENTER` on each axis that has equal padding on both sides.
 */
private fun alignmentFromIconPadding(figma: ContainerNode): Alignment {
    val padding = figma.padding.knownValue() ?: PaddingValues()
    fun isCentred(first: PaddingEdge, second: PaddingEdge): Boolean {
        val firstDp = padding.effectiveDp(first).knownValue() ?: return false
        val secondDp = padding.effectiveDp(second).knownValue() ?: return false
        return isWithinDesignRounding(firstDp, secondDp)
    }
    val horizontalCentred = isCentred(PaddingEdge.START, PaddingEdge.END)
    val verticalCentred = isCentred(PaddingEdge.TOP, PaddingEdge.BOTTOM)
    // In a row the primary axis is horizontal; in a column or a stack it is vertical.
    val primaryIsHorizontal = figma.direction.knownValue() == LayoutDirection.HORIZONTAL
    val primaryCentred = if (primaryIsHorizontal) horizontalCentred else verticalCentred
    val counterCentred = if (primaryIsHorizontal) verticalCentred else horizontalCentred
    return Alignment(
        primary = if (primaryCentred) IrValue.Known(PrimaryAlignment.CENTER) else figma.alignment.primary,
        counter = if (counterCentred) IrValue.Known(CounterAlignment.CENTER) else figma.alignment.counter
    )
}

/**
 * Walks up to [MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH] single-child hops inside [container] and
 * returns `true` when the innermost child is a [LeafNode] with [LeafKind.ICON].
 */
internal fun reachesSingleIconLeaf(container: ContainerNode): Boolean {
    var current: LayoutNode = container
    var depth = 0
    while (depth < MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH && current is ContainerNode && current.children.size == 1) {
        current = current.children.single()
        depth++
    }
    return current is LeafNode && current.kind == LeafKind.ICON
}

/**
 * Adopts [outerFrame]'s known constraints or bounding-box dimensions onto an unwrapped `GENERIC`
 * leaf when [leaf] itself has unresolved constraints (for example a progress bar track wrapping
 * a fill bar).
 */
private fun adoptOuterGenericBoxSize(
    leaf: LeafNode,
    outerFrame: ContainerNode,
    matchHints: LayoutMatchHints
): LeafNode {
    val hint = matchHints.findDesignSection(outerFrame)
    val horizontal = when {
        leaf.constraints.horizontal is IrValue.Known -> leaf.constraints.horizontal
        outerFrame.constraints.horizontal is IrValue.Known -> outerFrame.constraints.horizontal
        hint?.widthDp != null -> IrValue.Known(SizingRule.FIXED(hint.widthDp!!))
        else -> leaf.constraints.horizontal
    }
    val vertical = when {
        leaf.constraints.vertical is IrValue.Known -> leaf.constraints.vertical
        outerFrame.constraints.vertical is IrValue.Known -> outerFrame.constraints.vertical
        hint?.heightDp != null -> IrValue.Known(SizingRule.FIXED(hint.heightDp!!))
        else -> leaf.constraints.vertical
    }
    return if (horizontal == leaf.constraints.horizontal && vertical == leaf.constraints.vertical) {
        leaf
    } else {
        leaf.copy(constraints = leaf.constraints.copy(horizontal = horizontal, vertical = vertical))
    }
}

/**
 * When an icon wrapper frame with optical padding is unwrapped to a raw vector [LeafNode] whose
 * own axis constraints are `Unknown` or `Absent`, adopts the outermost frame's bounding-box size
 * (`widthDp`/`heightDp` from `DesignSectionHints`) so Compose `Icon(Modifier.size(...))` compares
 * against the intended icon box size.
 */
private fun adoptOuterIconBoxSize(
    leaf: LeafNode,
    outerFrame: ContainerNode,
    matchHints: LayoutMatchHints
): LeafNode {
    if (leaf.kind != LeafKind.ICON) return leaf
    val hint = matchHints.findDesignSection(outerFrame) ?: return leaf
    val horizontal = if (leaf.constraints.horizontal !is IrValue.Known && hint.widthDp != null) {
        IrValue.Known(SizingRule.FIXED(hint.widthDp!!))
    } else {
        leaf.constraints.horizontal
    }
    val vertical = if (leaf.constraints.vertical !is IrValue.Known && hint.heightDp != null) {
        IrValue.Known(SizingRule.FIXED(hint.heightDp!!))
    } else {
        leaf.constraints.vertical
    }
    return if (horizontal == leaf.constraints.horizontal && vertical == leaf.constraints.vertical) {
        leaf
    } else {
        leaf.copy(constraints = leaf.constraints.copy(horizontal = horizontal, vertical = vertical))
    }
}

/**
 * Folds up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] single-child structural `Container -> Container`
 * Figma wrapper layers during diffing when [compose] is a flat container whose direction or
 * expanded children fit the folded layout better, while preserving 1:1 matching whenever [compose]
 * itself uses two nested containers (for example `Card { Row { ... } }`).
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

    var current: ContainerNode = figma
    var depth = 0
    var foldedPaddedInner = false
    var foldedPaddedOuter = false
    var outerHadNoOwnPadding = false
    while (depth < MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH && current.children.size == 1) {
        val rawInner = current.children.single() as? ContainerNode ?: break
        val inner = stripDesignShadowLayers(rawInner, matchHints)
        val outerHasNoPadding = current.padding.isAbsentOrZero() || outerHadNoOwnPadding
        val isNeutralInner = isNeutralInnerContainer(inner, matchHints)
        val isPaddedStateLayer = !isNeutralInner &&
            isUndecoratedInnerContainer(inner, matchHints) &&
            (outerHasNoPadding || (foldedPaddedInner && hasOrthogonalPadding(current.padding, inner.padding)))
        current = when {
            (isNeutralInner || isPaddedStateLayer) && inner.direction is IrValue.Known -> {
                if (isPaddedStateLayer) {
                    foldedPaddedInner = true
                    outerHadNoOwnPadding = false
                }
                // Keep outer styling and constraints while combining padding and promoting inner flow/children.
                current.copy(
                    direction = inner.direction,
                    spacing = inner.spacing,
                    padding = current.padding.mergeWith(inner.padding, "Folded wrapper padding is unknown"),
                    alignment = if (inner.alignment == Alignment() && current.alignment != Alignment()) {
                        current.alignment
                    } else {
                        inner.alignment
                    },
                    children = stripChildDesignShadowLayers(inner.children, matchHints),
                    spacingLocations = inner.spacingLocations,
                    flow = inner.flow
                )
            }
            (isNeutralInnerContainer(current, matchHints) ||
                isPaddedOuterAroundStyledComponent(current, inner, effectiveCompose, matchHints)) &&
                !current.isOverlay &&
                !inner.isOverlay && !inner.isScrollable && inner.direction is IrValue.Known -> {
                // Promote a styled/padded inner container through a structural outer wrapper,
                // combining any outer wrapper padding onto the promoted inner container.
                val combinedPadding = if (current.padding.isAbsentOrZero()) {
                    inner.padding
                } else {
                    foldedPaddedOuter = true
                    outerHadNoOwnPadding = inner.padding.isAbsentOrZero()
                    current.padding.mergeWith(inner.padding, "Folded wrapper padding is unknown")
                }
                inner.copy(
                    padding = combinedPadding,
                    children = stripChildDesignShadowLayers(inner.children, matchHints),
                    constraints = mergeFoldedWrapperConstraints(outer = current.constraints, inner = inner.constraints)
                )
            }
            else -> break
        }
        depth++
    }

    if (current === figma) return figma
    val composeDir = effectiveCompose.direction.knownValue()
    val directionImproved = composeDir != null &&
        figma.direction.knownValue() != composeDir &&
        current.direction.knownValue() == composeDir
    // A padded outer wrapper only folds when the promoted inner container actually improves the
    // direction match (e.g. VERTICAL SearchBarWrapper -> HORIZONTAL SearchBar), so two-layer
    // containers such as ExposedDropdownMenuBox (STACK) stay intact.
    if (foldedPaddedOuter) return if (directionImproved) current else figma
    val childrenExpanded = current.children.size > 1 &&
        (visualCompose.size > 1 || visualCompose.any { it is RepeatNode })
    // Only expose a single leaf/text child when folding a padded state-layer (e.g. Button -> State-layer -> Text);
    // zero-padded icon wrappers are handled directly by child leaf unwrapping without altering button alignment.
    val leafChildExposed = foldedPaddedInner &&
        current.children.size == 1 &&
        current.children.single() !is ContainerNode &&
        visualCompose.size == 1 &&
        visualCompose.single() !is ContainerNode
    // Never unfold a design section whose outer frame differs from compose and whose folded children also disagree cleanly.
    return if (directionImproved || childrenExpanded || leafChildExposed) current else figma
}

/**
 * Returns true when two known [PaddingValues] occupy disjoint edges (for example horizontal-only
 * padding on a state-layer and vertical-only padding on its inner contents frame), so combining
 * them does not double-count any edge.
 */
private fun hasOrthogonalPadding(
    first: IrValue<PaddingValues>,
    second: IrValue<PaddingValues>
): Boolean {
    val a = first.knownValue() ?: return false
    val b = second.knownValue() ?: return false
    val aEdges = listOf(a.startDp, a.endDp, a.topDp, a.bottomDp)
    val bEdges = listOf(b.startDp, b.endDp, b.topDp, b.bottomDp)
    return aEdges.zip(bEdges).none { (x, y) -> x > 0f && y > 0f }
}

/**
 * Folds up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] Compose wrapper layers during diffing—preserving
 * `--dump-ir=compose` completely untouched—across three general Material 3 patterns:
 * 1. A styled `Card`/`ElevatedCard`/`OutlinedCard`/`Surface` wrapping one unstyled `Column`, `Row`, or `Box`.
 *    A background image behind the body is skipped, e.g. `Card { Box { Image(Modifier.fillMaxSize()); Column { ... } } }`
 *    folds into the `Column` (see [contentAboveBackdrop]).
 * 2. A transparent `IconButton`/`IconToggleButton` touch target wrapping one styled or explicitly sized container.
 * 3. An unstyled horizontal-inset `Box` inside a top app bar or marked navigation-bar slot wrapping a
 *    visual control, also through a condition whose branch is chosen against [figma]. The control takes
 *    over the slot's weight and horizontal placement.
 * 4. A box that only adds side insets around one text, when [figma] is a text, e.g.
 *    `Box(Modifier.padding(horizontal = 16.dp)) { Text("Label") }` gives the text.
 * 5. A section that can be expanded, drawn collapsed in the design (see [foldCollapsedSection]).
 *
 * Bails out whenever [figma] itself explicitly declares a two-layer structure with a non-neutral
 * inner container so 2-layer Figma vs 2-layer Compose components continue to match 1:1.
 *
 * @param compose Candidate Compose [LayoutNode] being aligned or evaluated.
 * @param figma Optional corresponding Figma node, used to preserve genuine 2-layer pairs.
 * @param matchHints Design section hints confirming undecorated Figma frames.
 * @param isTopAppBarSlot True when [compose] is a direct child of a Material 3 top app bar or of a
 *   container marked as a top or bottom navigation region.
 * @return Folded Compose [ContainerNode], the wrapped text for pattern 4, or [compose] unchanged.
 */
internal fun foldSingleChildComposeContainer(
    compose: LayoutNode,
    figma: LayoutNode? = null,
    matchHints: LayoutMatchHints = LayoutMatchHints(),
    isTopAppBarSlot: Boolean = false
): LayoutNode {
    if (compose !is ContainerNode) return compose
    if (figma is TextNode) unwrapPaddedComposeText(compose)?.let { return it }
    if (figma is ContainerNode && figma.children.size == 1) {
        val figmaInner = stripDesignShadowLayers(figma, matchHints).children.singleOrNull() as? ContainerNode
        if (figmaInner != null && !isNeutralInnerContainer(figmaInner, matchHints)) {
            return compose
        }
    }

    foldCollapsedSection(compose, figma)?.let { return it }

    var current: ContainerNode = compose
    var depth = 0
    while (depth < MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH) {
        // A surface such as `Card { Box { Image(Modifier.fillMaxSize()); Column { ... } } }` folds past
        // its background image into the `Column`, which holds the padding and spacing.
        val sole = filterVisualComposeNodes(current.children).singleOrNull()
            ?: contentAboveBackdrop(current).takeIf { current.role == ContainerRole.SURFACE }
            ?: break
        val inner = slotContent(current, sole, figma, isTopAppBarSlot) ?: break
        val folded = when {
            isStyledContainerWithLayoutBody(current, inner, figma) -> {
                current.copy(
                    direction = inner.direction,
                    spacing = inner.spacing,
                    spacingLocations = inner.spacingLocations,
                    alignment = inner.alignment,
                    padding = combineComposePadding(current.padding, inner.padding),
                    paddingLocations = mergePaddingLocations(current.paddingLocations, inner.paddingLocations),
                    children = inner.children,
                    flow = inner.flow,
                    constraints = mergeComposeSurfaceConstraints(current.constraints, inner.constraints),
                    isOptional = current.isOptional || inner.isOptional
                )
            }
            isTransparentIconButtonWrapper(current, inner) -> {
                promoteInnerComposeControl(outer = current, inner = inner)
            }
            isTopAppBarSlotInsetWrapper(current, isTopAppBarSlot) -> {
                promoteInnerComposeControl(outer = current, inner = inner).withSlotPlacement(current)
            }
            else -> null
        } ?: break
        current = folded
        depth++
    }
    return current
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
    if (compose.isOverlay || compose.isScrollable) return null
    val children = filterVisualComposeNodes(compose.children)
    if (children.size < 2) return null
    val shown = children.filterNot { it.isOptional || (it is ChoiceNode && it.hasEmptyAlternative) }
    val body = shown.singleOrNull() as? ContainerNode ?: return null
    if (body.isOverlay) return null
    val folded = compose.copy(
        direction = body.direction,
        spacing = body.spacing,
        spacingLocations = body.spacingLocations,
        alignment = body.alignment,
        padding = combineComposePadding(compose.padding, body.padding),
        paddingLocations = mergePaddingLocations(compose.paddingLocations, body.paddingLocations),
        children = body.children,
        flow = body.flow,
        constraints = mergeComposeSurfaceConstraints(compose.constraints, body.constraints)
    )
    // Look past design frames that only wrap one frame, e.g. a section around its header row.
    var shownDesign: ContainerNode = figma
    while (true) shownDesign = shownDesign.children.singleOrNull() as? ContainerNode ?: break
    if (shownDesign.children.size != filterVisualComposeNodes(body.children).size) return null
    val foldedScore = NodeSimilarityScorer.scoreNodePair(shownDesign, folded)
    return folded.takeIf { foldedScore >= NodeSimilarityScorer.scoreNodePair(shownDesign, compose) }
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
    if (compose.style != StyleProperties() || compose.isOverlay || compose.isScrollable) return null
    val isStack = compose.direction.knownValue() == LayoutDirection.STACK
    val visual = filterVisualComposeNodes(compose.children)
    // Optional layers only sit on top of the text in a `Box`; in a `Row` or `Column` they move it.
    val required = if (isStack) visual.filterNot { it.isOptional } else visual
    val text = required.singleOrNull() as? TextNode ?: return null
    if (!isStack && visual.size != 1) return null
    val padding = when (val value = compose.padding) {
        IrValue.Absent -> PaddingValues()
        else -> value.knownValue() ?: return null
    }
    // Only side insets are allowed, e.g. `padding(horizontal = 16.dp)`.
    val top = padding.effectiveDp(PaddingEdge.TOP).knownValue()
    val bottom = padding.effectiveDp(PaddingEdge.BOTTOM).knownValue()
    if (top != 0f || bottom != 0f) return null
    val box = compose.constraints
    // A plain `Box` takes the text's size, whatever its `contentAlignment`.
    // A plain `Column { Text("A") }` with no insets is left to the other folds.
    if (box == SizingConstraints()) return if (padding.isZero && !isStack) null else text
    return textInWidthSlot(compose, text, padding)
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
    val placement = when (box.alignment.counter.knownValue()) {
        CounterAlignment.START -> TextAlign.START
        CounterAlignment.CENTER -> TextAlign.CENTER
        CounterAlignment.END -> TextAlign.END
        null -> return null
    }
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
 * Moves the outer inset of a design container's first or last child onto the container when the
 * Compose container holds the same inset itself. The space is drawn the same either way, because
 * the child paints nothing in it. For example, a design row whose last child has `paddingRight = 16`
 * draws its content where `Row(Modifier.padding(end = 16.dp)) { ...; Row { ... } }` draws it.
 *
 * Only the main-axis edges are moved: start and end in a row, top and bottom in a column.
 * A child with a background or border keeps its inset, because its painted area would change.
 *
 * @param design Design container paired with [compose].
 * @param compose Compose container paired with [design].
 * @param roundingDp Allowed difference between the two insets, normally [ValidationContext.DESIGN_ROUNDING_DP].
 * @return [design] with the moved insets, or [design] unchanged.
 */
internal fun moveEdgeChildInsetToParent(design: ContainerNode, compose: ContainerNode, roundingDp: Float): ContainerNode {
    val direction = design.direction.knownValue() ?: return design
    if (direction != compose.direction.knownValue() || design.children.isEmpty()) return design
    val (leading, trailing) = when (direction) {
        LayoutDirection.HORIZONTAL -> PaddingEdge.START to PaddingEdge.END
        LayoutDirection.VERTICAL -> PaddingEdge.TOP to PaddingEdge.BOTTOM
        LayoutDirection.STACK -> return design
    }
    val composeChildren = filterVisualComposeNodes(compose.children)
    if (composeChildren.isEmpty()) return design
    var result = design
    result = moveInset(result, 0, leading, compose, composeChildren.first(), roundingDp)
    result = moveInset(result, result.children.lastIndex, trailing, compose, composeChildren.last(), roundingDp)
    return result
}

/**
 * Moves the inset on [edge] of the design child at [index] onto [design] when [compose] holds that
 * inset and its own edge child [composeChild] has none. See [moveEdgeChildInsetToParent].
 */
private fun moveInset(
    design: ContainerNode,
    index: Int,
    edge: PaddingEdge,
    compose: ContainerNode,
    composeChild: LayoutNode,
    roundingDp: Float
): ContainerNode {
    val child = design.children[index] as? ContainerNode ?: return design
    if (child.style.background != IrValue.Absent || child.style.border != IrValue.Absent) return design
    val childPadding = child.padding.knownValue() ?: return design
    val inset = childPadding.plainDp(edge) ?: return design
    if (inset <= 0f) return design
    val parentPadding = when (val value = design.padding) {
        IrValue.Absent -> PaddingValues()
        else -> value.knownValue() ?: return design
    }
    if (parentPadding.plainDp(edge) != 0f) return design
    val composeInset = compose.padding.knownValue()?.effectiveDp(edge)?.knownValue() ?: return design
    if (abs(composeInset - inset) > roundingDp) return design
    // The Compose edge child must not hold the inset as well, e.g. `Row(Modifier.padding(end = 16.dp))`.
    val composeChildInset = when (composeChild) {
        is ContainerNode -> when (val value = composeChild.padding) {
            IrValue.Absent -> 0f
            else -> value.knownValue()?.effectiveDp(edge)?.knownValue() ?: return design
        }
        else -> 0f
    }
    if (composeChildInset != 0f) return design
    val movedChild = child.copy(padding = IrValue.Known(childPadding.withEdge(edge, 0f)))
    return design.copy(
        padding = IrValue.Known(parentPadding.withEdge(edge, inset)),
        children = design.children.toMutableList().also { it[index] = movedChild }
    )
}

/** Returns the plain dp value on [edge], or `null` when the edge also has named or unreadable terms. */
private fun PaddingValues.plainDp(edge: PaddingEdge): Float? {
    if (!contributions[edge].isNullOrEmpty()) return null
    return when (edge) {
        PaddingEdge.TOP -> topDp
        PaddingEdge.START -> startDp
        PaddingEdge.BOTTOM -> bottomDp
        PaddingEdge.END -> endDp
    }
}

/** Returns these padding values with [edge] set to [dp]. */
private fun PaddingValues.withEdge(edge: PaddingEdge, dp: Float): PaddingValues = when (edge) {
    PaddingEdge.TOP -> copy(topDp = dp)
    PaddingEdge.START -> copy(startDp = dp)
    PaddingEdge.BOTTOM -> copy(bottomDp = dp)
    PaddingEdge.END -> copy(endDp = dp)
}

/**
 * Moves a divider at the edge of a Compose column onto the column as its border when the paired
 * design container draws the separator as its own stroke. For example, a design cell `Content` with
 * a 0.5dp bottom stroke and one child, paired with
 * `Column { Row { ... }; HorizontalDivider(thickness = 0.5.dp) }`, is compared as
 * `Column(border = 0.5dp) { Row { ... } }`, so the row pairs with the cell's child.
 *
 * The divider is kept as a child when the design has no border, when its stroke is not on the
 * divider's edge alone, or when the child counts would still differ, so a divider that the design
 * does not draw is still reported.
 *
 * @param compose Compose node paired with [figma].
 * @param figma Design node paired with [compose].
 * @return The column without the divider and with the divider as border, or [compose] unchanged.
 */
internal fun foldEdgeDividerIntoBorder(compose: LayoutNode, figma: LayoutNode): LayoutNode {
    if (compose !is ContainerNode || figma !is ContainerNode) return compose
    if (compose.direction.knownValue() != LayoutDirection.VERTICAL) return compose
    // The design must draw the line itself, e.g. a stroke on the cell frame.
    if (figma.style.border !is IrValue.Known || compose.style.border != IrValue.Absent) return compose
    // A gap between the content and the divider would move the line away from the edge.
    if (compose.spacing != IrValue.Absent && compose.spacing != IrValue.Known(Spacing.Uniform(0f))) return compose
    val visual = filterVisualComposeNodes(compose.children)
    if (visual.size < 2 || visual.size - 1 != figma.children.size) return compose
    // The divider must be the first or the last visible child, e.g. `Column { Row(); HorizontalDivider() }`.
    val divider = listOf(visual.first(), visual.last())
        .firstOrNull { it is LeafNode && it.kind == LeafKind.DIVIDER } as? LeafNode ?: return compose
    // The design stroke must be on that edge only, e.g. a line under the cell for a divider at the end.
    // A full outline draws four lines, so the divider stays a child and the difference is reported.
    val edge = if (divider === visual.last()) PaddingEdge.BOTTOM else PaddingEdge.TOP
    val designBorder = (figma.style.border as IrValue.Known).value
    if (designBorder.edges != setOf(edge)) return compose
    val thickness = (divider.constraints.vertical.knownValue() as? SizingRule.FIXED)
        ?.measure?.knownValue()?.valueDp?.knownValue()
    val border = BorderStroke(
        widthDp = thickness?.let { IrValue.Known(it) } ?: IrValue.Unknown("Divider thickness could not be read"),
        color = IrValue.Unknown("Divider colour is not read"),
        edges = setOf(edge)
    )
    return compose.copy(
        children = compose.children.filterNot { it === divider },
        style = compose.style.copy(border = IrValue.Known(border))
    )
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
    if (sole !is ChoiceNode || figma == null || !isTopAppBarSlotInsetWrapper(outer, isSlot)) return null
    return ChoiceBranchSelector().selectForSingleNode(figma, sole).nodes.singleOrNull() as? ContainerNode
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
        LayoutDirection.HORIZONTAL -> copy(alignment = alignment.copy(primary = IrValue.Known(PrimaryAlignment.valueOf(horizontal.name))))
        LayoutDirection.VERTICAL -> copy(alignment = alignment.copy(counter = IrValue.Known(horizontal)))
        else -> this
    }
}

/**
 * Returns `true` when [outer] is either a Material [ContainerRole.SURFACE] (such as `Card` or `Surface`)
 * or a styled plain `Box` (with background, border, or corner radius) wrapping an unstyled plain layout
 * body (such as `Column`, `Row`, or `Box`) with a known layout direction.
 *
 * @param outer Outer Material surface or styled `Box` container.
 * @param inner Sole visual child container inside [outer].
 * @return `true` when both layers represent a single logical surface + layout container.
 */
private fun isStyledContainerWithLayoutBody(
    outer: ContainerNode,
    inner: ContainerNode,
    figma: LayoutNode?
): Boolean {
    val isSurface = outer.role == ContainerRole.SURFACE
    val isStyledBoxMatchingDesignDirection = outer.isPlainStack &&
        outer.style != StyleProperties() &&
        (figma == null || (figma is ContainerNode && figma.direction == inner.direction))
    return (isSurface || isStyledBoxMatchingDesignDirection) &&
        !outer.isOverlay &&
        !outer.isScrollable &&
        inner.isPlainLayout &&
        !inner.isOverlay &&
        !inner.isScrollable &&
        inner.style == StyleProperties() &&
        inner.direction is IrValue.Known
}

/**
 * Returns `true` when [outer] is an unstyled, zero-padded, unsized [ContainerRole.ICON_BUTTON] touch target
 * (for example `IconButton`) wrapping a styled or explicitly sized visual inner container.
 *
 * @param outer Outer touch-target button container.
 * @param inner Sole visual child container inside [outer].
 * @return `true` when [outer] acts purely as a touch-target shell around a visual control.
 */
private fun isTransparentIconButtonWrapper(
    outer: ContainerNode,
    inner: ContainerNode
): Boolean {
    if (outer.role != ContainerRole.ICON_BUTTON || outer.isOverlay || outer.isScrollable) return false
    if (outer.style.background != IrValue.Absent || outer.style.border != IrValue.Absent) return false
    if (!outer.padding.isAbsentOrZero()) return false
    if (outer.constraints.horizontal != IrValue.Absent || outer.constraints.vertical != IrValue.Absent) return false
    return inner.style != StyleProperties() ||
        inner.constraints.horizontal is IrValue.Known ||
        inner.constraints.vertical is IrValue.Known
}

/**
 * Returns `true` when [outer] is an unstyled, unsized plain stack (for example `Box`) directly in a navigation-bar slot that
 * only supplies horizontal positioning padding around its visual button child. A weight such as
 * `Modifier.weight(1f)` is allowed, because it only divides the bar between its slots.
 *
 * @param outer Outer `Box` inside a top app bar or marked navigation-bar slot.
 * @param isTopAppBarSlot Whether the current alignment context is such a slot.
 * @return `true` when [outer] is purely a slot inset wrapper.
 */
private fun isTopAppBarSlotInsetWrapper(
    outer: ContainerNode,
    isTopAppBarSlot: Boolean
): Boolean {
    if (!isTopAppBarSlot || !outer.isPlainStack) return false
    if (outer.direction.knownValue() != LayoutDirection.STACK || outer.isOverlay || outer.isScrollable) return false
    if (outer.style != StyleProperties()) return false
    if (outer.constraints.horizontal != IrValue.Absent || outer.constraints.vertical != IrValue.Absent) return false
    return hasOnlyHorizontalOrZeroPadding(outer.padding)
}

/**
 * Promotes [inner] through a transparent outer touch-target or slot-inset wrapper while
 * retaining optionality, weight, and self-alignment declared on [outer].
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
        weight = if (outer.constraints.weight != IrValue.Absent) outer.constraints.weight else inner.constraints.weight,
        hasSelfAlignment = outer.constraints.hasSelfAlignment || inner.constraints.hasSelfAlignment
    )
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
 * Merges dimensional constraints between an outer `Card`/`Surface` and an inner `Column`/`Row`,
 * giving priority to non-Absent outer constraints while adopting inner `FIXED` sizing when the outer
 * surface left that axis unconstrained. Width bounds, height bounds and the touch target are kept the
 * same way, so `Card { Row(Modifier.heightIn(min = 84.dp)) }` stays at least 84dp tall after folding.
 *
 * @param outer Constraints declared on the outer surface.
 * @param inner Constraints declared on the inner linear body.
 * @return Effective [SizingConstraints] for the folded container.
 */
private fun mergeComposeSurfaceConstraints(
    outer: SizingConstraints,
    inner: SizingConstraints
): SizingConstraints = SizingConstraints(
    horizontal = if (outer.horizontal != IrValue.Absent) outer.horizontal else inner.horizontal,
    vertical = if (outer.vertical != IrValue.Absent) outer.vertical else inner.vertical,
    weight = if (outer.weight != IrValue.Absent) outer.weight else inner.weight,
    aspectRatio = if (outer.aspectRatio != IrValue.Absent) outer.aspectRatio else inner.aspectRatio,
    offset = if (outer.offset != IrValue.Absent) outer.offset else inner.offset,
    hasSelfAlignment = outer.hasSelfAlignment || inner.hasSelfAlignment,
    minimumInteractiveSizeDp = if (outer.minimumInteractiveSizeDp != IrValue.Absent) {
        outer.minimumInteractiveSizeDp
    } else {
        inner.minimumInteractiveSizeDp
    },
    minHeight = if (outer.minHeight != IrValue.Absent) outer.minHeight else inner.minHeight,
    maxHeight = if (outer.maxHeight != IrValue.Absent) outer.maxHeight else inner.maxHeight,
    minWidth = if (outer.minWidth != IrValue.Absent) outer.minWidth else inner.minWidth,
    maxWidth = if (outer.maxWidth != IrValue.Absent) outer.maxWidth else inner.maxWidth,
    // A finding points at the modifier that sets the size, so the line comes from the same layer as the size.
    widthLocation = if (outer.horizontal != IrValue.Absent) outer.widthLocation else inner.widthLocation,
    heightLocation = if (outer.vertical != IrValue.Absent) outer.heightLocation else inner.heightLocation
)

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
 * Merges sizing and layout constraints when folding a neutral outer Figma wrapper into its inner
 * container, preserving concrete outer placement while promoting inner `FIXED` bounds over wrapper `HUG`.
 *
 * @param outer Constraints on the outer neutral Figma wrapper.
 * @param inner Constraints on the inner Figma container being promoted.
 * @return Combined [SizingConstraints] for diff evaluation.
 */
private fun mergeFoldedWrapperConstraints(
    outer: SizingConstraints,
    inner: SizingConstraints
): SizingConstraints = SizingConstraints(
    horizontal = mergeFoldedAxis(outer.horizontal, inner.horizontal),
    vertical = mergeFoldedAxis(outer.vertical, inner.vertical),
    weight = if (outer.weight != IrValue.Absent) outer.weight else inner.weight,
    aspectRatio = if (inner.aspectRatio != IrValue.Absent) inner.aspectRatio else outer.aspectRatio,
    offset = if (inner.offset != IrValue.Absent) inner.offset else outer.offset,
    hasSelfAlignment = outer.hasSelfAlignment || inner.hasSelfAlignment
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
    outer != IrValue.Absent -> outer
    else -> inner
}

/**
 * Returns `true` when [container] adds no styling, clipping, overlay positioning, scrollability,
 * or non-zero edge padding, allowing it to participate in single-child container folding.
 *
 * @param container Figma container node inspected as a structural wrapper layer.
 * @param matchHints Layout match hints carrying `isUndecoratedFrame` metadata per Figma node ID.
 * @return `true` when [container] is purely structural and safe to fold.
 */
internal fun isNeutralInnerContainer(
    container: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (!isUndecoratedInnerContainer(container, matchHints)) return false
    return container.padding.isAbsentOrZero()
}

/**
 * Returns `true` when [container] adds no visual styling, clipping, overlay positioning, or
 * scrollability — even if it carries edge padding (for example a Design Kit `State-layer` or
 * `Content` frame inside a styled component).
 */
internal fun isUndecoratedInnerContainer(
    container: ContainerNode,
    matchHints: LayoutMatchHints
): Boolean {
    if (container.isOverlay || container.isScrollable) return false
    val sectionHint = matchHints.findDesignSection(container)
    if (sectionHint != null) return sectionHint.isUndecoratedFrame
    return container.style == StyleProperties()
}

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
    if (!isUndecoratedInnerContainer(outer, matchHints)) return false
    if (inner.style == StyleProperties()) return false
    if (compose.padding.isAbsentOrZero()) return false
    val padding = outer.padding.knownValue() ?: return false
    val crossEdges = when (outer.direction.knownValue()) {
        LayoutDirection.VERTICAL -> listOf(PaddingEdge.START, PaddingEdge.END)
        LayoutDirection.HORIZONTAL -> listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM)
        else -> PaddingEdge.entries
    }
    return crossEdges.any { (padding.effectiveDp(it).knownValue() ?: 0f) > 0f }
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
    val sectionHint = matchHints.findDesignSection(container)
    if (sectionHint != null) return sectionHint.isUndecoratedFrame
    return container.style == StyleProperties()
}

/**
 * Returns `true` when [padding] is `Absent` or all four edges resolve to at most
 * [MAX_OPTICAL_ICON_PADDING_DP] (optical insets inside an icon frame).
 */
private fun hasZeroOrOpticalIconPadding(padding: IrValue<PaddingValues>): Boolean {
    if (padding == IrValue.Absent) return true
    val known = (padding as? IrValue.Known)?.value ?: return false
    return PaddingEdge.entries.all { edge ->
        val dp = known.effectiveDp(edge).knownValue() ?: return false
        dp in 0f..MAX_OPTICAL_ICON_PADDING_DP
    }
}

/**
 * Returns `true` when [padding] around a text is `Absent` or one of two insets that do not move
 * the text sideways:
 * - a small trailing (`END`) inset (`<= 8dp`) with zero `START`/`TOP`/`BOTTOM` padding;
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
    return top == 0f && bottom == 0f && start == 0f && end in 0f..8f
}
