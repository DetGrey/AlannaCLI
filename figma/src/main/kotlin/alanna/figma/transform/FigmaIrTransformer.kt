package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.map
import alanna.core.ir.transform.RoundingGranularity
import alanna.core.ir.transform.roundSubpixels
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaStyledNode
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import kotlin.math.roundToInt

/**
 * Transforms raw Figma AST trees ([FigmaNode]) into normalized canonical IR trees ([LayoutNode])
 * in accordance with Parr Pattern 10 & Pattern 15 (FR-06, FR-07, FR-08, A.21).
 */
object FigmaIrTransformer {

    /**
     * Full transformation pipeline:
     * 1. Validates AutoLayout presence when [requireAutoLayout] is enabled.
     * 2. Maps [FigmaNode] to preliminary [LayoutNode] with normalized constraints ([FigmaConstraintNormalizer]).
     * 3. Executes the immutable [roundSubpixels] pass (FR-08).
     *
     * @param root The root [FigmaNode] extracted from Figma REST JSON.
     * @param requireAutoLayout If true, throws [MissingAutoLayoutException] when the subtree uses 0 AutoLayout containers.
     * @param granularity Subpixel rounding step granularity (defaults to [RoundingGranularity.ONE_DP]).
     * @return Normalized canonical [LayoutNode] ready for diffing or inspection.
     * @throws MissingAutoLayoutException If [requireAutoLayout] is true and no AutoLayout exists in the subtree.
     * @throws InvalidRootNodeException If [root] cannot be mapped to a valid IR node (e.g., an empty or unsupported root element).
     */
    fun transform(
        root: FigmaNode,
        requireAutoLayout: Boolean = true,
        granularity: RoundingGranularity = RoundingGranularity.ONE_DP
    ): LayoutNode {
        val preliminaryIr = toPreliminaryIr(root, requireAutoLayout = requireAutoLayout)
        return preliminaryIr.roundSubpixels(granularity)
    }

    /**
     * Phase 1 & 2: Builds the preliminary [LayoutNode] tree with normalized constraints
     * before applying the [roundSubpixels] pass.
     *
     * @throws MissingAutoLayoutException If [requireAutoLayout] is true and no AutoLayout exists in the subtree.
     * @throws InvalidRootNodeException If [root] cannot be mapped to a valid IR node.
     */
    fun toPreliminaryIr(
        root: FigmaNode,
        requireAutoLayout: Boolean = true
    ): LayoutNode {
        if (requireAutoLayout && isContainerCandidate(root) && !containsAnyAutoLayout(root)) {
            throw MissingAutoLayoutException(nodeId = root.id, nodeName = root.name)
        }

        return mapNode(root, parentLayoutMode = null, isRoot = true)
            ?: throw InvalidRootNodeException(
                nodeId = root.id,
                nodeName = root.name,
                nodeType = root.type
            )
    }

    private fun isContainerCandidate(node: FigmaNode): Boolean = when (node) {
        is FigmaFrameNode -> node.type != "BOOLEAN_OPERATION" &&
            !(node.children.isEmpty() && node.fills.orEmpty().any { it.visible && it.type == "IMAGE" })
        is FigmaInstanceNode -> true
        else -> false
    }

    private fun containsAnyAutoLayout(node: FigmaNode): Boolean = when (node) {
        is FigmaAutoLayoutNode -> node.visible && (node.hasAutoLayout || node.children.any { containsAnyAutoLayout(it) })
        is FigmaUnknownNode -> node.visible && node.children.any { containsAnyAutoLayout(it) }
        else -> false
    }

    /**
     * Checks whether [node] or any of its visible descendants carries an image fill.
     */
    private fun hasImageFillInSubtree(node: FigmaNode): Boolean = when (node) {
        is FigmaAutoLayoutNode -> node.fills.orEmpty().any { it.visible && it.type == "IMAGE" } ||
            node.children.any { it.visible && hasImageFillInSubtree(it) }
        is FigmaVectorNode -> node.fills.orEmpty().any { it.visible && it.type == "IMAGE" }
        is FigmaUnknownNode -> node.children.any { it.visible && hasImageFillInSubtree(it) }
        else -> false
    }

    /**
     * Maps a boolean operation into a single canonical [LeafNode].
     * Child vector paths and union layers represent drawing segments of the shape rather than layout children.
     */
    private fun mapBooleanOperation(
        node: FigmaFrameNode,
        parentLayoutMode: String?,
        isRoot: Boolean
    ): LeafNode {
        val hasImageFill = hasImageFillInSubtree(node)
        val kind = when {
            hasImageFill -> LeafKind.IMAGE
            node.type == "LINE" -> LeafKind.DIVIDER
            else -> LeafKind.ICON
        }
        val subtreeStyle = extractSubtreeStyle(node)
        val (tint, effectiveStyle) = extractLeafTintAndStyle(kind, subtreeStyle)
        return LeafNode(
            kind = kind,
            tint = tint,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
            style = effectiveStyle,
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
        )
    }

    /**
     * Promotes an icon leaf's solid vector fill from [StyleProperties.background] into [LeafNode.tint]
     * so Figma icon colors align 1:1 with Compose `Icon(..., tint = ...)` (mirroring [TextNode.color]).
     */
    private fun extractLeafTintAndStyle(
        kind: LeafKind,
        style: StyleProperties
    ): Pair<IrValue<ColorValue>, StyleProperties> {
        if (kind != LeafKind.ICON) {
            return IrValue.Absent to style
        }
        val tint: IrValue<ColorValue> = when (val bg = style.background) {
            is IrValue.Known -> when (val paint = bg.value) {
                is BackgroundStyle.Solid -> IrValue.Known(paint.color)
                is BackgroundStyle.Gradient -> IrValue.Unknown("Figma icon fill is not a readable solid color")
            }
            is IrValue.Unknown -> bg
            IrValue.Absent -> IrValue.Absent
        }
        return tint to style.copy(background = IrValue.Absent)
    }

    /**
     * Extracts visual styling for a collapsed vector subtree, prioritizing direct styles on [node]
     * and falling back to the first styled descendant shape.
     */
    private fun extractSubtreeStyle(node: FigmaNode): StyleProperties {
        val directStyle = extractDirectNodeStyle(node)
        if (directStyle.background is IrValue.Known || directStyle.border is IrValue.Known) {
            return directStyle
        }
        val descendantStyle = findFirstDescendantStyle(node)
        return if (descendantStyle != null) {
            directStyle.copy(
                background = descendantStyle.background,
                border = descendantStyle.border
            )
        } else {
            directStyle
        }
    }

    private fun extractDirectNodeStyle(node: FigmaNode): StyleProperties = when (node) {
        is FigmaStyledNode -> extractStyle(node)
        else -> StyleProperties()
    }

    private fun findFirstDescendantStyle(node: FigmaNode): StyleProperties? {
        val children = when (node) {
            is FigmaAutoLayoutNode -> node.children
            is FigmaUnknownNode -> node.children
            else -> emptyList()
        }
        for (child in children) {
            if (!child.visible) continue
            val childStyle = extractDirectNodeStyle(child)
            if (childStyle.background is IrValue.Known || childStyle.border is IrValue.Known) {
                return childStyle
            }
            val nested = findFirstDescendantStyle(child)
            if (nested != null) return nested
        }
        return null
    }

    private fun mapLeafImage(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: String?,
        isRoot: Boolean
    ): LeafNode {
        return LeafNode(
            kind = LeafKind.IMAGE,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
            style = extractStyle(node),
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
        )
    }

    /**
     * Maps a Figma node and its visible content to IR, skipping nodes that cannot be represented.
     */
    private fun mapNode(
        node: FigmaNode,
        parentLayoutMode: String?,
        isRoot: Boolean = false
    ): LayoutNode? = when (node) {
        is FigmaFrameNode -> {
            val hasImageFill = node.fills.orEmpty().any { it.visible && it.type == "IMAGE" }
            when {
                node.type == "BOOLEAN_OPERATION" -> mapBooleanOperation(node, parentLayoutMode, isRoot)
                node.children.isEmpty() && hasImageFill -> mapLeafImage(node, parentLayoutMode, isRoot)
                else -> mapContainer(node, parentLayoutMode, isRoot)
            }
        }

        is FigmaInstanceNode -> mapContainer(node, parentLayoutMode, isRoot)

        is FigmaTextNode -> TextNode(
            text = node.characters,
            fontSizeSp = mapFontSize(node.style?.fontSize),
            fontWeight = mapFontWeight(node.style?.fontWeight),
            color = mapFillColor(node.fills),
            textAlign = mapTextAlign(node.style?.textAlignHorizontal),
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
            style = StyleProperties(),
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
        )

        is FigmaVectorNode -> {
            val hasImageFill = node.fills.orEmpty().any { it.visible && it.type == "IMAGE" }
            val kind = when {
                hasImageFill -> LeafKind.IMAGE
                node.type == "VECTOR" -> LeafKind.ICON
                node.type == "LINE" -> LeafKind.DIVIDER
                else -> LeafKind.GENERIC
            }
            val (tint, effectiveStyle) = extractLeafTintAndStyle(kind, extractStyle(node))
            LeafNode(
                kind = kind,
                tint = tint,
                id = node.id,
                name = node.name,
                sourceLocation = null,
                constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
                style = effectiveStyle,
                isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
            )
        }

        is FigmaUnknownNode -> {
            val mappedChildren = node.children.mapNotNull { child ->
                if (child.visible) mapNode(child, parentLayoutMode) else null
            }
            if (mappedChildren.isEmpty()) {
                null
            } else {
                ContainerNode(
                    direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
                    spacing = IrValue.Absent,
                    padding = IrValue.Absent,
                    alignment = Alignment(primary = IrValue.Absent, counter = IrValue.Absent),
                    children = mappedChildren,
                    id = node.id,
                    name = node.name
                )
            }
        }
    }

    /**
     * Builds a container from Figma layout data, style, and visible children.
     * Prunes empty, unstyled non-root containers (no visible children, background, or border).
     */
    private fun mapContainer(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: String?,
        isRoot: Boolean = false
    ): ContainerNode? {
        val direction: IrValue<LayoutDirection> = when (node.layoutMode) {
            "VERTICAL" -> IrValue.Known(LayoutDirection.VERTICAL)
            "HORIZONTAL" -> IrValue.Known(LayoutDirection.HORIZONTAL)
            else -> IrValue.Unknown("Figma container lacks Auto Layout direction")
        }

        val spacing = when {
            node.layoutMode == null || node.layoutMode == "NONE" || direction is IrValue.Unknown -> IrValue.Absent
            direction == IrValue.Known(LayoutDirection.STACK) -> IrValue.Unknown("Figma layout mode is unsupported")
            node.primaryAxisAlignItems == "SPACE_BETWEEN" -> IrValue.Absent
            else -> mapItemSpacing(node.itemSpacing)
        }

        val padding = when {
            node.layoutMode == null || node.layoutMode == "NONE" || direction is IrValue.Unknown -> IrValue.Absent
            direction == IrValue.Known(LayoutDirection.STACK) -> IrValue.Unknown("Figma layout mode is unsupported")
            else -> IrValue.Known(PaddingValues()
                .withContribution(PaddingEdge.TOP, mapPaddingDimension(node.paddingTop))
                .withContribution(PaddingEdge.START, mapPaddingDimension(node.paddingLeft))
                .withContribution(PaddingEdge.BOTTOM, mapPaddingDimension(node.paddingBottom))
                .withContribution(PaddingEdge.END, mapPaddingDimension(node.paddingRight)))
        }

        val alignment = FigmaConstraintNormalizer.normalizeAlignment(
            primaryAxisAlignItems = node.primaryAxisAlignItems,
            counterAxisAlignItems = node.counterAxisAlignItems,
            hasLayout = node.layoutMode != null && node.layoutMode != "NONE" && direction is IrValue.Known
        )

        // Filter out hidden elements (visible = false) promptly during ingestion (A.21)
        val mappedChildren = node.children.mapNotNull { child ->
            if (child.visible) mapNode(child, parentLayoutMode = node.layoutMode) else null
        }
        val style = extractStyle(node)
        if (!isRoot && mappedChildren.isEmpty() && style.background == IrValue.Absent && style.border == IrValue.Absent) {
            return null
        }

        return ContainerNode(
            direction = direction,
            spacing = spacing,
            padding = padding,
            alignment = alignment,
            children = mappedChildren,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
            style = style,
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
        )
    }

    /**
     * Returns true when [node] uses `layoutPositioning = "ABSOLUTE"` inside an Auto Layout parent,
     * indicating an overlay child stacked out of main-axis flow order (RC-16).
     */
    private fun isAbsoluteOverlayInAutoLayout(
        node: FigmaSizedNode,
        parentLayoutMode: String?,
        isRoot: Boolean
    ): Boolean = !isRoot &&
        node.layoutPositioning == "ABSOLUTE" &&
        (parentLayoutMode == "VERTICAL" || parentLayoutMode == "HORIZONTAL")

    private fun mapTextAlign(align: String?): IrValue<TextAlign> = when (align) {
        "LEFT" -> TextAlign.LEFT
        "CENTER" -> TextAlign.CENTER
        "RIGHT" -> TextAlign.RIGHT
        "JUSTIFIED" -> TextAlign.JUSTIFY
        else -> null
    }.knownOrUnknown("Figma text alignment is missing or unsupported")

    private fun toPositiveFloatIrValue(value: Float?, label: String): IrValue<Float> = when {
        value == null -> IrValue.Unknown("Figma $label is missing")
        !value.isFinite() -> IrValue.Unknown("Figma $label is non-finite ($value)")
        value < 0f -> IrValue.Unknown("Figma $label is negative ($value)")
        else -> IrValue.Known(value)
    }

    private fun mapItemSpacing(spacing: Float?): IrValue<Spacing> = when {
        spacing == null -> IrValue.Unknown("Figma item spacing is missing")
        !spacing.isFinite() -> IrValue.Unknown("Figma item spacing is non-finite ($spacing)")
        else -> IrValue.Known(Spacing.Uniform(spacing))
    }

    private fun mapFontSize(fontSize: Float?): IrValue<Float> = when {
        fontSize == null -> IrValue.Unknown("Figma font size is missing")
        !fontSize.isFinite() -> IrValue.Unknown("Figma font size is non-finite ($fontSize)")
        fontSize < 0f -> IrValue.Unknown("Figma font size is negative ($fontSize)")
        else -> IrValue.Known(fontSize)
    }

    private fun mapFontWeight(fontWeight: Float?): IrValue<Int> = when {
        fontWeight == null -> IrValue.Unknown("Figma font weight is missing")
        !fontWeight.isFinite() -> IrValue.Unknown("Figma font weight is non-finite ($fontWeight)")
        fontWeight !in 1f..1000f -> IrValue.Unknown("Figma font weight out of range ($fontWeight)")
        else -> IrValue.Known(fontWeight.roundToInt())
    }

    private fun mapPaddingDimension(value: Float?): IrValue<DimensionValue> = when {
        value == null -> IrValue.Unknown("Figma padding is missing")
        !value.isFinite() -> IrValue.Unknown("Figma padding is non-finite ($value)")
        value < 0f -> IrValue.Unknown("Figma padding is negative ($value)")
        else -> IrValue.Known(DimensionValue.Literal(value))
    }

    /**
     * Reads the fill, border, and corner radii for a Figma node.
     */
    private fun extractStyle(node: FigmaStyledNode): StyleProperties {
        val background = mapFillColor(node.fills).map { BackgroundStyle.Solid(it) }
        val radius = node.cornerRadius
        val effectiveCornerRadius = if (node.rectangleCornerRadii.isNotEmpty()) {
            val radii = (0..3).map { index ->
                toPositiveFloatIrValue(node.rectangleCornerRadii.getOrNull(index), "corner radius")
            }
            IrValue.Known(CornerRadius(radii[0], radii[1], radii[2], radii[3]))
        } else {
            when {
                radius == null -> IrValue.Unknown("Figma corner radius is missing")
                !radius.isFinite() -> IrValue.Unknown("Figma corner radius is non-finite ($radius)")
                radius < 0f -> IrValue.Unknown("Figma corner radius is negative ($radius)")
                else -> IrValue.Known(CornerRadius.all(radius))
            }
        }

        val border = when (val color = mapFillColor(node.strokes, "stroke")) {
            IrValue.Absent -> IrValue.Absent
            else -> if (node.strokes == null) IrValue.Unknown("Figma did not provide strokes")
            else IrValue.Known(BorderStroke(
                toPositiveFloatIrValue(node.strokeWeight, "stroke width"),
                color
            ))
        }

        return StyleProperties(
            background = background,
            cornerRadius = effectiveCornerRadius,
            border = border,
            elevationDp = IrValue.Unknown("Figma effects do not specify Compose elevation")
        )
    }

    /**
     * Reads one visible solid fill as a color.
     * An empty list confirms absence. Missing or unreadable fill data stays unknown.
     */
    private fun mapFillColor(paints: List<FigmaPaint>?, kind: String = "fill"): IrValue<ColorValue> {
        // An empty list confirms absence. Missing data does not tell us whether there was a fill.
        val visible = paints?.filter { it.visible } ?: return IrValue.Unknown("Figma did not provide ${kind}s")
        if (visible.isEmpty()) return IrValue.Absent
        if (visible.size > 1) return IrValue.Unknown("Multiple Figma ${kind}s")
        return extractFirstSolidColor(visible).knownOrUnknown("Figma $kind is not a readable solid color")
    }

    private fun extractFirstSolidColor(paints: List<FigmaPaint>): ColorValue.Literal? {
        val solidPaint = paints.firstOrNull { it.visible && it.type == "SOLID" && it.color != null }
            ?: return null
        return solidPaint.color?.toArgbHex(solidPaint.opacity)?.let { ColorValue.Literal(it) }
    }
}
