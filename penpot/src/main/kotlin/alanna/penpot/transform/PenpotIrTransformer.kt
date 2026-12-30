package alanna.penpot.transform

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.GridLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.transform.RoundingGranularity
import alanna.core.ir.transform.roundSubpixels
import alanna.design.DesignValues
import alanna.penpot.model.PenpotFlexDir
import alanna.penpot.model.PenpotGridDir
import alanna.penpot.model.PenpotLayoutType
import alanna.penpot.model.PenpotLayoutWrap
import alanna.penpot.model.PenpotMargin
import alanna.penpot.model.PenpotNode
import alanna.penpot.model.PenpotShape
import alanna.penpot.model.PenpotShapeType

/**
 * Transforms reconstructed Penpot AST trees ([PenpotNode]) into canonical IR trees ([LayoutNode]).
 */
object PenpotIrTransformer {

    private const val MAX_DIVIDER_THICKNESS_DP: Float = 2f
    private const val MIN_DIVIDER_LENGTH_RATIO: Float = 8f
    private const val TOKEN_KEY_ROW_GAP: String = "rowGap"
    private const val TOKEN_KEY_COLUMN_GAP: String = "columnGap"

    /**
     * Transforms [root] into canonical IR and applies [roundSubpixels] with [granularity].
     *
     * @param root Reconstructed root [PenpotNode].
     * @param granularity Subpixel rounding granularity (defaults to [RoundingGranularity.ONE_DP]).
     * @return Normalized canonical [LayoutNode] ready for diffing or inspection.
     */
    fun transform(
        root: PenpotNode,
        granularity: RoundingGranularity = RoundingGranularity.ONE_DP
    ): LayoutNode {
        val preliminary = mapNode(root, parentFlexDir = null, isRoot = true)
            ?: throw IllegalArgumentException(
                "Root Penpot node '${root.name}' (${root.id}) could not be mapped to canonical IR."
            )
        return preliminary.roundSubpixels(granularity)
    }

    private fun mapNode(
        node: PenpotNode,
        parentFlexDir: PenpotFlexDir?,
        isRoot: Boolean = false
    ): LayoutNode? {
        if (!node.isVisible) return null
        val shape = node.shape
        return when (shape.shapeType) {
            PenpotShapeType.FRAME, PenpotShapeType.GROUP -> mapContainerOrLeaf(node, parentFlexDir, isRoot)
            PenpotShapeType.TEXT -> mapText(shape, parentFlexDir, isRoot)
            PenpotShapeType.PATH,
            PenpotShapeType.BOOL,
            PenpotShapeType.SVG_RAW,
            PenpotShapeType.RECT,
            PenpotShapeType.CIRCLE,
            PenpotShapeType.IMAGE -> mapLeaf(shape, parentFlexDir, isRoot)
            PenpotShapeType.UNKNOWN -> mapUnknownContainer(node, parentFlexDir)
        }
    }

    private fun mapContainerOrLeaf(
        node: PenpotNode,
        parentFlexDir: PenpotFlexDir?,
        isRoot: Boolean
    ): LayoutNode? {
        val shape = node.shape
        if (!isRoot && node.children.isEmpty() && shape.fills.hasVisibleImage()) {
            return mapImageLeaf(shape, parentFlexDir)
        }
        if (!isRoot && PenpotVectorMapper.isVectorDrawing(node)) {
            return PenpotVectorMapper.mapVectorDrawing(
                node = node,
                parentFlexDir = parentFlexDir,
                isOverlay = isAbsoluteOverlay(shape, parentFlexDir, isRoot = false)
            )
        }
        return mapContainer(node, parentFlexDir, isRoot)
    }

    private fun mapContainer(
        node: PenpotNode,
        parentFlexDir: PenpotFlexDir?,
        isRoot: Boolean
    ): ContainerNode? {
        val shape = node.shape
        val layoutType = shape.layoutType
        val direction = resolveContainerDirection(shape, layoutType)
        val hasFlex = layoutType == PenpotLayoutType.FLEX && direction is IrValue.Known
        val childFlexDir = if (hasFlex) shape.flexDir else null
        val visibleChildren = node.children.filter { it.isVisible }
        val mappedChildren = visibleChildren.mapNotNull { mapNode(it, parentFlexDir = childFlexDir) }

        val style = PenpotStyleMapper.extractStyle(shape)
        if (!isRoot && mappedChildren.isEmpty() && style.background == IrValue.Absent && style.border == IrValue.Absent) {
            return null
        }

        val alignment = PenpotConstraintNormalizer.normalizeAlignment(
            justifyContent = shape.justifyContent,
            alignItems = shape.alignItems,
            hasFlexLayout = hasFlex
        )
        val (effectivePadding, effectiveSpacing) = resolveEffectivePaddingAndSpacing(
            shape,
            direction,
            alignment.primary,
            visibleChildren
        )

        return ContainerNode(
            direction = direction,
            spacing = effectiveSpacing,
            padding = effectivePadding,
            alignment = alignment,
            children = mappedChildren,
            id = shape.id,
            name = shape.name,
            sourceLocation = null,
            constraints = PenpotConstraintNormalizer.normalizeConstraints(shape, parentFlexDir),
            style = style,
            isOverlay = isAbsoluteOverlay(shape, parentFlexDir, isRoot),
            flow = mapFlowLayout(shape, direction),
            grid = mapGridLayout(shape, direction)
        )
    }

    private fun resolveContainerDirection(
        shape: PenpotShape,
        layoutType: PenpotLayoutType?
    ): IrValue<LayoutDirection> = when (layoutType) {
        PenpotLayoutType.FLEX -> when {
            shape.flexDir?.isVertical == true -> IrValue.Known(LayoutDirection.VERTICAL)
            shape.flexDir?.isHorizontal == true -> IrValue.Known(LayoutDirection.HORIZONTAL)
            else -> IrValue.Unknown("Penpot Flex container direction is missing or unsupported")
        }
        PenpotLayoutType.GRID -> when (shape.gridDir) {
            PenpotGridDir.COLUMN -> IrValue.Known(LayoutDirection.HORIZONTAL)
            PenpotGridDir.ROW, null -> IrValue.Known(LayoutDirection.VERTICAL)
            PenpotGridDir.UNKNOWN -> IrValue.Unknown("Penpot CSS Grid direction '${shape.layoutGridDir}' is unsupported")
        }
        PenpotLayoutType.UNKNOWN -> IrValue.Unknown("Penpot layout mode '${shape.layout}' is unsupported")
        null -> IrValue.Unknown("Penpot container lacks Flex layout direction")
    }

    /**
     * Resolves container padding and main-axis spacing for [shape], folding Flex child
     * `layoutItemMargin` values into the enclosing container's outer padding and sibling gaps.
     */
    private fun resolveEffectivePaddingAndSpacing(
        shape: PenpotShape,
        direction: IrValue<LayoutDirection>,
        primaryAlignment: IrValue<PrimaryAlignment>,
        visibleChildren: List<PenpotNode>
    ): Pair<IrValue<PaddingValues>, IrValue<Spacing>> {
        val layoutType = shape.layoutType
        val childFlexDir = if (layoutType == PenpotLayoutType.FLEX && direction is IrValue.Known) shape.flexDir else null
        val basePadding = resolveContainerPadding(shape, layoutType)
        val baseSpacing = resolveContainerSpacing(shape, layoutType, direction, primaryAlignment)
        return applyFlexChildMargins(childFlexDir, visibleChildren, basePadding, baseSpacing)
    }

    private fun resolveContainerPadding(shape: PenpotShape, layoutType: PenpotLayoutType?): IrValue<PaddingValues> {
        if (layoutType != PenpotLayoutType.FLEX && layoutType != PenpotLayoutType.GRID) return IrValue.Absent
        val padding = shape.layoutPadding ?: return IrValue.Known(PaddingValues())
        return IrValue.Known(
            PaddingValues(
                topDp = nonNegativeOrNull(padding.p1) ?: 0f,
                endDp = nonNegativeOrNull(padding.p2) ?: 0f,
                bottomDp = nonNegativeOrNull(padding.p3) ?: 0f,
                startDp = nonNegativeOrNull(padding.p4) ?: 0f
            )
        )
    }

    private fun resolveContainerSpacing(
        shape: PenpotShape,
        layoutType: PenpotLayoutType?,
        direction: IrValue<LayoutDirection>,
        primaryAlignment: IrValue<PrimaryAlignment>
    ): IrValue<Spacing> {
        if (layoutType != PenpotLayoutType.FLEX && layoutType != PenpotLayoutType.GRID) return IrValue.Absent
        val primary = primaryAlignment.knownValue()
        if (primary?.isDistributed == true) {
            return IrValue.Absent
        }
        val isVertical = direction.knownValue() == LayoutDirection.VERTICAL
        return resolveAxisGap(shape, isVerticalAxis = isVertical)
    }

    private fun resolveAxisGap(shape: PenpotShape, isVerticalAxis: Boolean): IrValue<Spacing> {
        val gap = shape.layoutGap ?: return IrValue.Known(Spacing.Uniform(0f))
        val rawGap = if (isVerticalAxis) gap.rowGap else gap.columnGap
        val resolved = nonNegativeOrNull(rawGap) ?: 0f
        val gapTokenKey = if (isVerticalAxis) TOKEN_KEY_ROW_GAP else TOKEN_KEY_COLUMN_GAP
        val gapToken = shape.appliedTokens[gapTokenKey]?.trim()
        val spacing = if (!gapToken.isNullOrEmpty()) {
            Spacing.Token(DimensionValue.TokenRef(name = gapToken, resolvedDp = IrValue.Known(resolved)))
        } else {
            Spacing.Uniform(resolved)
        }
        return IrValue.Known(spacing)
    }

    /**
     * Folds Penpot Flex `layoutItemMargin` on flow children into the enclosing container's
     * main-axis outer padding (leading edge of first child, trailing edge of last child) and
     * sibling gaps ([Spacing.Variable] or [Spacing.Uniform]).
     */
    private fun applyFlexChildMargins(
        flexDir: PenpotFlexDir?,
        visibleChildren: List<PenpotNode>,
        basePadding: IrValue<PaddingValues>,
        baseSpacing: IrValue<Spacing>
    ): Pair<IrValue<PaddingValues>, IrValue<Spacing>> {
        if (flexDir == null) return basePadding to baseSpacing
        val flowChildren = visibleChildren.filterNot { it.shape.layoutItemAbsolute }
        if (flowChildren.isEmpty() || flowChildren.none { hasPositiveMargin(it.shape.layoutItemMargin) }) {
            return basePadding to baseSpacing
        }
        val isVertical = flexDir.isVertical
        val leadMargins = flowChildren.map { mainAxisStartMargin(it.shape.layoutItemMargin, isVertical) }
        val trailMargins = flowChildren.map { mainAxisEndMargin(it.shape.layoutItemMargin, isVertical) }

        val updatedPadding = addEdgeMargins(basePadding, isVertical, leadMargins.first(), trailMargins.last())
        val updatedSpacing = addGapMargins(baseSpacing, leadMargins, trailMargins)
        return updatedPadding to updatedSpacing
    }

    private fun addEdgeMargins(
        basePadding: IrValue<PaddingValues>,
        isVertical: Boolean,
        firstLead: Float,
        lastTrail: Float
    ): IrValue<PaddingValues> {
        if (firstLead == 0f && lastTrail == 0f) return basePadding
        val current = basePadding.knownValue() ?: return basePadding
        val startEdge = if (isVertical) PaddingEdge.TOP else PaddingEdge.START
        val endEdge = if (isVertical) PaddingEdge.BOTTOM else PaddingEdge.END
        var result = current
        if (firstLead > 0f) {
            result = result.withContribution(startEdge, IrValue.Known(DimensionValue.Literal(firstLead)))
        }
        if (lastTrail > 0f) {
            result = result.withContribution(endEdge, IrValue.Known(DimensionValue.Literal(lastTrail)))
        }
        return IrValue.Known(result)
    }

    private fun addGapMargins(
        baseSpacing: IrValue<Spacing>,
        leadMargins: List<Float>,
        trailMargins: List<Float>
    ): IrValue<Spacing> {
        val gapCount = leadMargins.size - 1
        if (gapCount <= 0) return baseSpacing
        val baseUniform = when (val current = baseSpacing.knownValue()) {
            is Spacing.Uniform -> current.valueDp
            is Spacing.Token -> current.token.resolvedDp.knownValue() ?: return baseSpacing
            else -> return baseSpacing
        }
        val gaps = List(gapCount) { index -> baseUniform + trailMargins[index] + leadMargins[index + 1] }
        val first = gaps.first()
        val combined = if (gaps.all { it == first }) Spacing.Uniform(first) else Spacing.Variable(gaps)
        return IrValue.Known(combined)
    }

    private fun hasPositiveMargin(margin: PenpotMargin?): Boolean {
        if (margin == null) return false
        return (nonNegativeOrNull(margin.m1) ?: 0f) > 0f ||
            (nonNegativeOrNull(margin.m2) ?: 0f) > 0f ||
            (nonNegativeOrNull(margin.m3) ?: 0f) > 0f ||
            (nonNegativeOrNull(margin.m4) ?: 0f) > 0f
    }

    private fun mainAxisStartMargin(margin: PenpotMargin?, isVertical: Boolean): Float =
        nonNegativeOrNull(if (isVertical) margin?.m1 else margin?.m4) ?: 0f

    private fun mainAxisEndMargin(margin: PenpotMargin?, isVertical: Boolean): Float =
        nonNegativeOrNull(if (isVertical) margin?.m3 else margin?.m2) ?: 0f

    private fun mapFlowLayout(shape: PenpotShape, direction: IrValue<LayoutDirection>): FlowLayout? {
        if (shape.layoutType != PenpotLayoutType.FLEX || shape.wrapType != PenpotLayoutWrap.WRAP) return null
        val axis = direction.knownValue()
        if (axis != LayoutDirection.HORIZONTAL && axis != LayoutDirection.VERTICAL) return null
        return FlowLayout(lineSpacing = resolveAxisGap(shape, isVerticalAxis = axis == LayoutDirection.HORIZONTAL))
    }

    /**
     * Maps a Penpot CSS Grid container (`layout == "grid"`) into canonical [GridLayout] metadata.
     *
     * Vertical grids (`layoutGridDir == "row"` or omitted) derive `spanCount` from `layoutGridColumns`
     * and `crossAxisSpacing` from `columnGap`; horizontal grids (`"column"`) use `layoutGridRows`
     * and `rowGap`.
     */
    private fun mapGridLayout(shape: PenpotShape, direction: IrValue<LayoutDirection>): GridLayout? {
        if (shape.layoutType != PenpotLayoutType.GRID) return null
        val axis = direction.knownValue() ?: return null
        val isVertical = axis == LayoutDirection.VERTICAL
        val tracks = if (isVertical) shape.layoutGridColumns else shape.layoutGridRows
        val spanCount = if (tracks.isNotEmpty()) {
            IrValue.Known(tracks.size)
        } else {
            IrValue.Unknown("Penpot CSS Grid track count is missing")
        }
        return GridLayout(
            spanCount = spanCount,
            crossAxisSpacing = resolveAxisGap(shape, isVerticalAxis = !isVertical)
        )
    }

    private fun mapText(shape: PenpotShape, parentFlexDir: PenpotFlexDir?, isRoot: Boolean): TextNode {
        val extracted = PenpotStyleMapper.extractText(shape)
        return TextNode(
            text = extracted.text,
            fontSizeSp = extracted.fontSizeSp,
            fontWeight = extracted.fontWeight,
            fontFamily = extracted.fontFamily,
            lineHeightSp = extracted.lineHeightSp,
            color = extracted.color,
            textAlign = extracted.textAlign,
            id = shape.id,
            name = shape.name,
            sourceLocation = null,
            constraints = PenpotConstraintNormalizer.normalizeConstraints(shape, parentFlexDir),
            style = StyleProperties(),
            isOverlay = isAbsoluteOverlay(shape, parentFlexDir, isRoot)
        )
    }

    private fun mapLeaf(shape: PenpotShape, parentFlexDir: PenpotFlexDir?, isRoot: Boolean): LeafNode {
        val kind = resolveLeafKind(shape)
        val rawStyle = applyCircleRadius(shape, PenpotStyleMapper.extractStyle(shape))
        val (tint, effectiveStyle) = PenpotStyleMapper.extractLeafTintAndStyle(kind, rawStyle)
        return LeafNode(
            kind = kind,
            tint = tint,
            id = shape.id,
            name = shape.name,
            sourceLocation = null,
            constraints = PenpotConstraintNormalizer.normalizeConstraints(shape, parentFlexDir),
            style = effectiveStyle,
            isOverlay = isAbsoluteOverlay(shape, parentFlexDir, isRoot)
        )
    }

    private fun mapImageLeaf(shape: PenpotShape, parentFlexDir: PenpotFlexDir?): LeafNode = LeafNode(
        kind = LeafKind.IMAGE,
        id = shape.id,
        name = shape.name,
        sourceLocation = null,
        constraints = PenpotConstraintNormalizer.normalizeConstraints(shape, parentFlexDir),
        style = PenpotStyleMapper.extractStyle(shape),
        isOverlay = isAbsoluteOverlay(shape, parentFlexDir, isRoot = false)
    )

    private fun mapUnknownContainer(node: PenpotNode, parentFlexDir: PenpotFlexDir?): ContainerNode? {
        val mappedChildren = node.children.mapNotNull { mapNode(it, parentFlexDir) }
        if (mappedChildren.isEmpty()) return null
        return ContainerNode(
            direction = IrValue.Unknown("Penpot shape type '${node.shape.type}' is unsupported"),
            spacing = IrValue.Absent,
            padding = IrValue.Absent,
            alignment = Alignment(IrValue.Absent, IrValue.Absent),
            children = mappedChildren,
            id = node.id,
            name = node.name
        )
    }

    private fun resolveLeafKind(shape: PenpotShape): LeafKind = when {
        shape.shapeType == PenpotShapeType.IMAGE || shape.fills.hasVisibleImage() -> LeafKind.IMAGE
        isThinDividerShape(shape) -> LeafKind.DIVIDER
        shape.shapeType in setOf(PenpotShapeType.PATH, PenpotShapeType.BOOL, PenpotShapeType.SVG_RAW) -> LeafKind.ICON
        else -> LeafKind.GENERIC
    }

    private fun isThinDividerShape(shape: PenpotShape): Boolean {
        if (shape.shapeType != PenpotShapeType.RECT && shape.shapeType != PenpotShapeType.PATH) return false
        val bounds = shape.validBounds() ?: return false
        val shortSide = minOf(bounds.width, bounds.height)
        val longSide = maxOf(bounds.width, bounds.height)
        return shortSide in 0f..MAX_DIVIDER_THICKNESS_DP && longSide >= shortSide.coerceAtLeast(1f) * MIN_DIVIDER_LENGTH_RATIO
    }

    private fun applyCircleRadius(shape: PenpotShape, style: StyleProperties): StyleProperties {
        if (shape.shapeType != PenpotShapeType.CIRCLE) return style
        val bounds = shape.validBounds() ?: return style
        return if (DesignValues.isCircularSize(bounds.width, bounds.height)) {
            style.copy(cornerRadius = IrValue.Known(CornerRadius.Circular))
        } else {
            style
        }
    }

    private fun isAbsoluteOverlay(shape: PenpotShape, parentFlexDir: PenpotFlexDir?, isRoot: Boolean): Boolean =
        !isRoot && shape.layoutItemAbsolute && parentFlexDir != null
}
