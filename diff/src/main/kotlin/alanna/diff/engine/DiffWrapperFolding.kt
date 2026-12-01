package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue

private val MATERIAL_SURFACE_CONTAINER_NAMES: Set<String> =
    setOf("Card", "ElevatedCard", "OutlinedCard", "Surface")

private val SURFACE_BODY_CONTAINER_NAMES: Set<String> =
    setOf("Column", "Row", "Box")

private val TRANSPARENT_ICON_BUTTON_NAMES: Set<String> =
    setOf("IconButton", "IconToggleButton")

private const val MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH: Int = 2
private const val MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH: Int = 2
private const val MAX_OPTICAL_ICON_PADDING_DP: Float = 6f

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
    is ContainerNode -> foldSingleChildFigmaContainer(figma, compose, matchHints)
    else -> figma
}

/**
 * Unwraps up to [MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH] unstyled, zero-padded, non-overlay
 * single-child Figma container wrappers when matching against a bare Compose [TextNode] or
 * [LeafNode], exposing the inner leaf or text directly for R4 evaluation while leaving valid
 * `Container ↔ Container` pairs and styled/padded/clipping wrappers untouched (RC-28).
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
    if (!isZeroOrAbsentPadding(compose.padding)) return figma
    if (compose.constraints.horizontal.knownValue() !is SizingRule.FIXED ||
        compose.constraints.vertical.knownValue() !is SizingRule.FIXED
    ) return figma
    val composeChild = filterVisualComposeNodes(compose.children).singleOrNull() as? LeafNode ?: return figma
    if (composeChild.kind != LeafKind.ICON && composeChild.kind != LeafKind.IMAGE) return figma

    return figma.copy(
        padding = IrValue.Known(PaddingValues()),
        constraints = figma.constraints.copy(
            horizontal = IrValue.Known(SizingRule.FIXED(hint.widthDp!!)),
            vertical = IrValue.Known(SizingRule.FIXED(hint.heightDp!!))
        )
    )
}

/**
 * Walks up to [MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH] single-child hops inside [container] and
 * returns `true` when the innermost child is a [LeafNode] with [LeafKind.ICON].
 */
private fun reachesSingleIconLeaf(container: ContainerNode): Boolean {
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
    val effectiveCompose = foldSingleChildComposeContainer(compose, figma, matchHints) as? ContainerNode ?: compose
    val visualCompose = filterVisualComposeNodes(effectiveCompose.children)
    if (visualCompose.size == 1 && visualCompose.single() is ContainerNode) {
        return figma
    }

    var current: ContainerNode = figma
    var depth = 0
    while (depth < MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH && current.children.size == 1) {
        val rawInner = current.children.single() as? ContainerNode ?: break
        val inner = stripDesignShadowLayers(rawInner, matchHints)
        current = when {
            isNeutralInnerContainer(inner, matchHints) && inner.direction is IrValue.Known -> {
                // Keep outer styling, padding, and constraints while promoting inner layout flow and children.
                current.copy(
                    direction = inner.direction,
                    spacing = inner.spacing,
                    alignment = inner.alignment,
                    children = stripChildDesignShadowLayers(inner.children, matchHints),
                    spacingLocations = inner.spacingLocations,
                    flow = inner.flow
                )
            }
            isNeutralInnerContainer(current, matchHints) && !current.isOverlay &&
                !inner.isOverlay && !inner.isScrollable && inner.direction is IrValue.Known -> {
                // Promote a styled/padded inner container through a purely structural outer wrapper.
                inner.copy(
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
    val childrenExpanded = current.children.size > 1 &&
        (visualCompose.size > 1 || visualCompose.any { it is RepeatNode })
    // Never unfold a design section whose outer frame differs from compose and whose folded children also disagree cleanly.
    return if (directionImproved || childrenExpanded) current else figma
}

/**
 * Folds up to [MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH] Compose wrapper layers during diffing—preserving
 * `--dump-ir=compose` completely untouched—across three general Material 3 patterns:
 * 1. A styled `Card`/`ElevatedCard`/`OutlinedCard`/`Surface` wrapping one unstyled `Column`, `Row`, or `Box`.
 * 2. A transparent `IconButton`/`IconToggleButton` touch target wrapping one styled or explicitly sized container.
 * 3. An unstyled horizontal-inset `Box` inside a `TopAppBar` slot wrapping a visual control.
 *
 * Bails out whenever [figma] itself explicitly declares a two-layer structure with a non-neutral
 * inner container so 2-layer Figma vs 2-layer Compose components continue to match 1:1.
 *
 * @param compose Candidate Compose [LayoutNode] being aligned or evaluated.
 * @param figma Optional corresponding Figma node, used to preserve genuine 2-layer pairs.
 * @param matchHints Design section hints confirming undecorated Figma frames.
 * @param isTopAppBarSlot True when [compose] is a direct child inside a Material 3 top app bar slot.
 * @return Folded Compose [ContainerNode] for diff comparison, or [compose] unchanged.
 */
internal fun foldSingleChildComposeContainer(
    compose: LayoutNode,
    figma: LayoutNode? = null,
    matchHints: LayoutMatchHints = LayoutMatchHints(),
    isTopAppBarSlot: Boolean = false
): LayoutNode {
    if (compose !is ContainerNode) return compose
    if (figma is ContainerNode && figma.children.size == 1) {
        val figmaInner = stripDesignShadowLayers(figma, matchHints).children.singleOrNull() as? ContainerNode
        if (figmaInner != null && !isNeutralInnerContainer(figmaInner, matchHints)) {
            return compose
        }
    }

    var current: ContainerNode = compose
    var depth = 0
    while (depth < MAX_STRUCTURAL_CONTAINER_FOLD_DEPTH) {
        val visualChildren = filterVisualComposeNodes(current.children)
        if (visualChildren.size != 1) break
        val inner = visualChildren.single() as? ContainerNode ?: break
        val folded = when {
            isMaterialSurfaceWithLayoutBody(current, inner) -> {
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
            isTransparentIconButtonWrapper(current, inner) ||
                isTopAppBarSlotInsetWrapper(current, isTopAppBarSlot) -> {
                promoteInnerComposeControl(outer = current, inner = inner)
            }
            else -> null
        } ?: break
        current = folded
        depth++
    }
    return current
}

/**
 * Returns `true` when [outer] is a `Card`/`Surface` container wrapping an unstyled
 * `Column`, `Row`, or `Box` body with a known layout direction.
 *
 * @param outer Outer Material surface container.
 * @param inner Sole visual child container inside [outer].
 * @return `true` when both layers represent a single logical surface + layout container.
 */
private fun isMaterialSurfaceWithLayoutBody(
    outer: ContainerNode,
    inner: ContainerNode
): Boolean = outer.name in MATERIAL_SURFACE_CONTAINER_NAMES &&
    !outer.isOverlay &&
    !outer.isScrollable &&
    inner.name in SURFACE_BODY_CONTAINER_NAMES &&
    !inner.isOverlay &&
    !inner.isScrollable &&
    inner.style == StyleProperties() &&
    inner.direction is IrValue.Known

/**
 * Returns `true` when [outer] is an unstyled, zero-padded, unsized `IconButton` or
 * `IconToggleButton` touch target wrapping a styled or explicitly sized visual inner container.
 *
 * @param outer Outer touch-target button container.
 * @param inner Sole visual child container inside [outer].
 * @return `true` when [outer] acts purely as a touch-target shell around a visual control.
 */
private fun isTransparentIconButtonWrapper(
    outer: ContainerNode,
    inner: ContainerNode
): Boolean {
    if (outer.name !in TRANSPARENT_ICON_BUTTON_NAMES || outer.isOverlay || outer.isScrollable) return false
    if (outer.style.background != IrValue.Absent || outer.style.border != IrValue.Absent) return false
    if (!isZeroOrAbsentPadding(outer.padding)) return false
    if (outer.constraints.horizontal != IrValue.Absent || outer.constraints.vertical != IrValue.Absent) return false
    return inner.style != StyleProperties() ||
        inner.constraints.horizontal is IrValue.Known ||
        inner.constraints.vertical is IrValue.Known
}

/**
 * Returns `true` when [outer] is an unstyled, unsized `Box` directly in a `TopAppBar` slot that
 * only supplies horizontal positioning padding around its visual button child.
 *
 * @param outer Outer `Box` inside a `TopAppBar` slot.
 * @param isTopAppBarSlot Whether the current alignment context is a direct `TopAppBar` slot.
 * @return `true` when [outer] is purely a slot inset wrapper.
 */
private fun isTopAppBarSlotInsetWrapper(
    outer: ContainerNode,
    isTopAppBarSlot: Boolean
): Boolean {
    if (!isTopAppBarSlot || outer.name != "Box") return false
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
): IrValue<PaddingValues> = when {
    outer == IrValue.Absent || outer == IrValue.Known(PaddingValues()) -> inner
    inner == IrValue.Absent || inner == IrValue.Known(PaddingValues()) -> outer
    outer is IrValue.Known && inner is IrValue.Known -> IrValue.Known(outer.value + inner.value)
    else -> (outer as? IrValue.Unknown) ?: (inner as? IrValue.Unknown) ?: IrValue.Unknown("Combined padding is unknown")
}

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
 * surface left that axis unconstrained.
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
    hasSelfAlignment = outer.hasSelfAlignment || inner.hasSelfAlignment
)

/**
 * Returns `true` when [padding] is `Absent` or resolves to `0dp` on all four edges.
 *
 * @param padding Padding [IrValue] to inspect.
 * @return `true` when zero padding is applied.
 */
private fun isZeroOrAbsentPadding(padding: IrValue<PaddingValues>): Boolean =
    padding == IrValue.Absent || padding == IrValue.Known(PaddingValues())

/**
 * Returns `true` when [padding] introduces no concrete top or bottom inset (`0dp` or absent vertical edges).
 *
 * @param padding Padding [IrValue] from a `TopAppBar` slot `Box`.
 * @return `true` when vertical edges carry zero inset.
 */
private fun hasOnlyHorizontalOrZeroPadding(padding: IrValue<PaddingValues>): Boolean {
    if (isZeroOrAbsentPadding(padding)) return true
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
    if (container.isOverlay || container.isScrollable) return false
    if (container.padding != IrValue.Absent && container.padding != IrValue.Known(PaddingValues())) return false
    val sectionHint = matchHints.findDesignSection(container)
    if (sectionHint != null) return sectionHint.isUndecoratedFrame
    return container.style == StyleProperties()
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
        else -> container.padding == IrValue.Absent || container.padding == IrValue.Known(PaddingValues())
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
 * Returns `true` when [padding] is `Absent` or carries only a small trailing (`END`) inset
 * (`<= 8dp`) with zero `START`/`TOP`/`BOTTOM` padding.
 */
private fun hasZeroOrTrailingTextPadding(padding: IrValue<PaddingValues>): Boolean {
    if (padding == IrValue.Absent) return true
    val known = (padding as? IrValue.Known)?.value ?: return false
    val top = known.effectiveDp(PaddingEdge.TOP).knownValue() ?: return false
    val bottom = known.effectiveDp(PaddingEdge.BOTTOM).knownValue() ?: return false
    val start = known.effectiveDp(PaddingEdge.START).knownValue() ?: return false
    val end = known.effectiveDp(PaddingEdge.END).knownValue() ?: return false
    return top == 0f && bottom == 0f && start == 0f && end in 0f..8f
}
