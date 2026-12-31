package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.map
import alanna.core.ir.transform.RoundingGranularity
import alanna.core.ir.transform.roundSubpixels
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPrimaryAxisAlign
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import alanna.figma.transform.FigmaDesignHintsCollector.COEXTENSIVE_BOUNDS_TOLERANCE_PX
import alanna.figma.transform.FigmaDesignHintsCollector.SURFACE_BACKGROUND_SHAPE_TYPES
import alanna.figma.transform.FigmaDesignHintsCollector.isCoextensiveBounds
import alanna.figma.transform.FigmaDesignHintsCollector.isCoveringSurfaceShape
import alanna.figma.transform.FigmaIrTransformer.withSurfaceShapeStyle
import alanna.figma.transform.FigmaStyleMapper.extractLeafTintAndStyle
import alanna.figma.transform.FigmaStyleMapper.extractStyle
import alanna.figma.transform.FigmaStyleMapper.hasEffectiveClipping
import alanna.figma.transform.FigmaStyleMapper.mapEffectiveTextAlign
import alanna.figma.transform.FigmaStyleMapper.mapFillColor
import alanna.figma.transform.FigmaStyleMapper.mapFontFamily
import alanna.figma.transform.FigmaStyleMapper.mapFontWeight
import alanna.figma.transform.FigmaStyleMapper.mapLineHeight
import alanna.figma.transform.FigmaVectorMapper.backdropFor
import alanna.figma.transform.FigmaVectorMapper.isIconGlyph
import alanna.figma.transform.FigmaVectorMapper.isVectorDrawing
import alanna.figma.transform.FigmaVectorMapper.mapBooleanOperation
import alanna.figma.transform.FigmaVectorMapper.mapIconGlyph
import alanna.figma.transform.FigmaVectorMapper.mapVectorDrawing
import kotlin.math.abs

/**
 * Transforms raw Figma AST trees ([FigmaNode]) into normalized canonical IR trees ([LayoutNode])
 * in accordance with Parr Pattern 10 & Pattern 15 (FR-06, FR-07, FR-08).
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

    /**
     * Checks whether [node] represents a structural container candidate eligible for Auto Layout validation.
     *
     * @param node Root or candidate Figma AST node.
     * @return `true` when [node] should be treated as a layout container rather than an image leaf or boolean shape.
     */
    private fun isContainerCandidate(node: FigmaNode): Boolean = when (node) {
        is FigmaFrameNode -> node.type != "BOOLEAN_OPERATION" &&
            !(node.children.isEmpty() && node.fills.hasVisibleImage())
        is FigmaInstanceNode -> true
        else -> false
    }

    /**
     * Checks whether [node] or any visible descendant activates Figma Auto Layout.
     *
     * @param node Subtree root to inspect.
     * @return `true` when at least one visible Auto Layout container exists in the subtree.
     */
    private fun containsAnyAutoLayout(node: FigmaNode): Boolean = when (node) {
        is FigmaAutoLayoutNode -> node.isShown && (node.hasAutoLayout || node.children.any { containsAnyAutoLayout(it) })
        is FigmaUnknownNode -> node.isShown && node.children.any { containsAnyAutoLayout(it) }
        else -> false
    }

    /**
     * Maps an image-filled leaf container without children into a canonical [LeafNode] with [LeafKind.IMAGE].
     *
     * @param node Empty container holding a visible image fill.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @param isRoot Whether [node] is the document root being transformed.
     * @return Image [LeafNode] carrying sizing constraints, style, and overlay state.
     */
    private fun mapLeafImage(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: FigmaLayoutMode?,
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
     *
     * @param node Source Figma AST node.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container, or `null` at root.
     * @param isRoot Whether [node] is the root screen node.
     * @param backdrop Solid colour of the nearest painted ancestor, or `null` when it is unknown.
     * @return Canonical [LayoutNode], or `null` if [node] is pruned (e.g., empty unstyled non-root container).
     */
    private fun mapNode(
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean = false,
        backdrop: FigmaColor? = null
    ): LayoutNode? = when (node) {
        is FigmaFrameNode -> when {
            node.type == "BOOLEAN_OPERATION" -> mapBooleanOperation(node, parentLayoutMode, isRoot)
            !isRoot && isVectorDrawing(node, backdrop) -> mapVectorDrawing(node, parentLayoutMode, backdrop)
            node.children.isEmpty() && node.fills.hasVisibleImage() -> mapLeafImage(node, parentLayoutMode, isRoot)
            else -> mapContainer(node, parentLayoutMode, isRoot, backdrop)
        }
        is FigmaInstanceNode -> if (!isRoot && isVectorDrawing(node, backdrop)) {
            mapVectorDrawing(node, parentLayoutMode, backdrop)
        } else {
            mapContainer(node, parentLayoutMode, isRoot, backdrop)
        }
        is FigmaTextNode -> if (!isRoot && isIconGlyph(node.characters)) {
            mapIconGlyph(node, parentLayoutMode)
        } else {
            mapText(node, parentLayoutMode, isRoot)
        }
        is FigmaVectorNode -> mapVector(node, parentLayoutMode, isRoot)
        is FigmaUnknownNode -> mapUnknownNode(node, parentLayoutMode, backdrop)
    }

    /**
     * Maps a text layer with its wording, typography and colour.
     */
    private fun mapText(node: FigmaTextNode, parentLayoutMode: FigmaLayoutMode?, isRoot: Boolean): TextNode = TextNode(
        text = node.characters,
        fontSizeSp = mapNonNegative(node.style?.fontSize, "font size"),
        fontWeight = mapFontWeight(node.style?.fontWeight),
        fontFamily = mapFontFamily(node),
        lineHeightSp = mapLineHeight(node.style),
        // A text layer at 50% opacity draws its black fill as #80000000, like Color.Black.copy(alpha = 0.5f).
        color = mapFillColor(node.fills, layerOpacity = node.opacity),
        textAlign = mapEffectiveTextAlign(node),
        id = node.id,
        name = node.name,
        sourceLocation = null,
        constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
        style = StyleProperties(),
        isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
    )

    /**
     * Maps a drawn shape to a leaf: an image when it has an image fill, otherwise an icon for a path, a
     * divider for a line, and a generic leaf for shapes such as a rectangle.
     */
    private fun mapVector(node: FigmaVectorNode, parentLayoutMode: FigmaLayoutMode?, isRoot: Boolean): LeafNode {
        val kind = when {
            node.fills.hasVisibleImage() -> LeafKind.IMAGE
            node.type == "VECTOR" -> LeafKind.ICON
            node.type == "LINE" -> LeafKind.DIVIDER
            else -> LeafKind.GENERIC
        }
        val (tint, effectiveStyle) = extractLeafTintAndStyle(kind, extractStyle(node))
        val constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode)
        return LeafNode(
            kind = kind,
            tint = tint,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = if (kind == LeafKind.DIVIDER) withLineThickness(constraints, node.strokeWeight) else constraints,
            style = effectiveStyle,
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot)
        )
    }

    /**
     * Maps a node type Alanna does not know to a container without direction, so its children are still compared.
     *
     * @return The container, or `null` when no visible child can be represented.
     */
    private fun mapUnknownNode(
        node: FigmaUnknownNode,
        parentLayoutMode: FigmaLayoutMode?,
        backdrop: FigmaColor?
    ): ContainerNode? {
        val children = node.children.mapNotNull { child ->
            if (child.isShown) mapNode(child, parentLayoutMode, backdrop = backdrop) else null
        }
        if (children.isEmpty()) return null
        return ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            spacing = IrValue.Absent,
            padding = IrValue.Absent,
            alignment = Alignment(primary = IrValue.Absent, counter = IrValue.Absent),
            children = children,
            id = node.id,
            name = node.name
        )
    }

    /**
     * Maps the visible children of a frame without Auto Layout. A filled rectangle or ellipse that the
     * next layers are drawn inside, e.g. an inner circle with a symbol on top, becomes a container that
     * holds those layers and is painted like the shape. This is how Compose writes it:
     * `Box(Modifier.background(color, CircleShape)) { Icon(...) }`.
     *
     * The shape is only wrapped when exactly one layer lies inside it and that layer is a text or a
     * leaf, such as an icon. A shape with several layers on top, e.g. a panel with a title and an
     * image, stays a sibling, because Compose may draw such a panel behind its content as a sibling.
     *
     * A shape that covers the whole frame is left to [withSurfaceShapeStyle].
     *
     * @param node Frame, group or instance without Auto Layout.
     * @param backdrop Solid colour the children are drawn on, or `null` when it is unknown.
     * @return Mapped children in drawing order.
     */
    private fun mapFreeChildren(node: FigmaAutoLayoutNode, backdrop: FigmaColor?): List<LayoutNode> {
        val visible = node.children.filter { it.isShown }
        val mapped = mutableListOf<LayoutNode>()
        var index = 0
        while (index < visible.size) {
            val child = visible[index]
            val shape = child as? FigmaVectorNode
            val shapeBox = shape?.absoluteBoundingBox?.validBounds()
            if (shape != null && shapeBox != null && isInsetSurfaceShape(shape, node)) {
                // Count the layers right after the shape while they lie inside it.
                var end = index + 1
                while (end < visible.size && liesInside(visible[end], shapeBox)) end++
                // Only one text or leaf on the shape is wrapped, e.g. a circle with one symbol on top.
                val inner = if (end == index + 2) {
                    mapNode(visible[index + 1], node.layoutMode, backdrop = backdropFor(shape, backdrop))
                } else {
                    null
                }
                if (inner is LeafNode || inner is TextNode) {
                    mapped.add(mapShapeContainer(shape, listOf(inner), node.layoutMode))
                    index = end
                    continue
                }
            }
            mapNode(child, node.layoutMode, backdrop = backdrop)?.let(mapped::add)
            index++
        }
        return mapped
    }

    /**
     * Checks whether [shape] is a painted rectangle or ellipse inside [parent] that does not cover all
     * of it, so it can be a surface for the layers drawn on top of it.
     */
    private fun isInsetSurfaceShape(shape: FigmaVectorNode, parent: FigmaAutoLayoutNode): Boolean =
        shape.type in SURFACE_BACKGROUND_SHAPE_TYPES &&
            shape.fills.orEmpty().any { it.visible } &&
            !shape.fills.hasVisibleImage() &&
            !isCoextensiveBounds(shape.absoluteBoundingBox, parent.absoluteBoundingBox)

    /**
     * Checks whether the bounding box of [layer] lies inside [box], allowing [COEXTENSIVE_BOUNDS_TOLERANCE_PX].
     */
    private fun liesInside(layer: FigmaNode, box: DesignBounds): Boolean {
        val inner = (layer as? FigmaSizedNode)?.absoluteBoundingBox?.validBounds() ?: return false
        return box.holdsWithin(inner, COEXTENSIVE_BOUNDS_TOLERANCE_PX)
    }

    /**
     * Builds the container for a surface shape and the layers drawn inside it. The container keeps the
     * shape's ID, name, size and paint.
     *
     * @param shape Rectangle or ellipse that paints the surface.
     * @param children Mapped layers drawn inside the shape.
     * @param parentLayoutMode Auto Layout direction of the frame holding the shape.
     * @return Container without Auto Layout, painted like [shape].
     */
    private fun mapShapeContainer(
        shape: FigmaVectorNode,
        children: List<LayoutNode>,
        parentLayoutMode: FigmaLayoutMode?
    ): ContainerNode = ContainerNode(
        direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
        spacing = IrValue.Absent,
        padding = IrValue.Absent,
        alignment = Alignment(primary = IrValue.Absent, counter = IrValue.Absent),
        children = children,
        id = shape.id,
        name = shape.name,
        sourceLocation = null,
        constraints = FigmaConstraintNormalizer.normalizeConstraints(shape, parentLayoutMode),
        style = shapeStyle(shape),
        isOverlay = isAbsoluteOverlayInAutoLayout(shape, parentLayoutMode, false)
    )

    /**
     * Reads the style of a surface shape. An ellipse with equal sides is a circle, like `CircleShape`.
     */
    private fun shapeStyle(shape: FigmaVectorNode): StyleProperties {
        val style = extractStyle(shape)
        val box = shape.absoluteBoundingBox
        val width = box?.width
        val height = box?.height
        val isCircle = shape.type == "ELLIPSE" && width != null && height != null &&
            abs(width - height) <= COEXTENSIVE_BOUNDS_TOLERANCE_PX
        return if (isCircle) style.copy(cornerRadius = IrValue.Known(CornerRadius.Circular)) else style
    }

    /**
     * Gives a frame without its own paint the paint and shape of its first child when that child is a
     * rectangle or ellipse covering the whole frame. The diff leaves such a child out as the frame's
     * surface (see [FigmaDesignHintsCollector.collectShadowLayerIds]), so its paint is compared on the frame instead.
     *
     * @param node Container being mapped.
     * @param style Style read from [node] itself.
     * @return [style] with the surface shape's background, corner and border, or [style] unchanged.
     */
    private fun withSurfaceShapeStyle(node: FigmaAutoLayoutNode, style: StyleProperties): StyleProperties {
        val first = node.children.firstOrNull() ?: return style
        if (!isCoveringSurfaceShape(first, node)) return style
        val surface = when (first) {
            is FigmaVectorNode -> shapeStyle(first)
            is FigmaFrameNode -> extractStyle(first)
            else -> return style
        }
        return style.copy(
            background = surface.background,
            cornerRadius = surface.cornerRadius,
            border = if (style.border is IrValue.Absent) surface.border else style.border
        )
    }

    /**
     * Builds a container from Figma layout data, style, and visible children.
     * Prunes empty, unstyled non-root containers (no visible children, background, or border).
     *
     * @param node Auto Layout container frame or component instance in Figma.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container, or `null` at root.
     * @param isRoot Whether [node] is the root screen container.
     * @param backdrop Solid colour of the nearest painted ancestor, or `null` when it is unknown.
     * @return Mapped [ContainerNode], or `null` when pruned.
     */
    private fun mapContainer(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean = false,
        backdrop: FigmaColor? = null
    ): ContainerNode? {
        val direction: IrValue<LayoutDirection> = when (node.layoutMode) {
            FigmaLayoutMode.VERTICAL -> IrValue.Known(LayoutDirection.VERTICAL)
            FigmaLayoutMode.HORIZONTAL -> IrValue.Known(LayoutDirection.HORIZONTAL)
            else -> IrValue.Unknown("Figma container lacks Auto Layout direction")
        }

        val spacing = when {
            node.layoutMode == null || node.layoutMode == FigmaLayoutMode.NONE || direction is IrValue.Unknown -> IrValue.Absent
            direction == IrValue.Known(LayoutDirection.STACK) -> IrValue.Unknown("Figma layout mode is unsupported")
            node.primaryAxisAlignItems == FigmaPrimaryAxisAlign.SPACE_BETWEEN -> IrValue.Absent
            else -> mapItemSpacing(node.itemSpacing)
        }

        val padding = when {
            node.layoutMode == null || node.layoutMode == FigmaLayoutMode.NONE || direction is IrValue.Unknown -> IrValue.Absent
            direction == IrValue.Known(LayoutDirection.STACK) -> IrValue.Unknown("Figma layout mode is unsupported")
            else -> IrValue.Known(autoLayoutPadding(node))
        }

        val alignment = FigmaConstraintNormalizer.normalizeAlignment(
            primaryAxisAlignItems = node.primaryAxisAlignItems,
            counterAxisAlignItems = node.counterAxisAlignItems,
            hasLayout = node.layoutMode != null && node.layoutMode != FigmaLayoutMode.NONE && direction is IrValue.Known
        )

        // Filter out hidden elements (visible = false) promptly during ingestion
        val childBackdrop = backdropFor(node, backdrop)
        val emptyFrames = mutableListOf<FigmaNode>()
        val mappedChildren = if (direction is IrValue.Unknown) {
            mapFreeChildren(node, childBackdrop)
        } else {
            node.children.mapNotNull { child ->
                if (!child.visible) return@mapNotNull null
                // A layer with opacity 0 draws nothing, but the space it takes is still there.
                val mapped = if (child.isShown) mapNode(child, parentLayoutMode = node.layoutMode, backdrop = childBackdrop) else null
                if (mapped == null) emptyFrames.add(child)
                mapped
            }
        }
        val style = withSurfaceShapeStyle(node, extractStyle(node))
        if (!isRoot && mappedChildren.isEmpty() && style.background == IrValue.Absent && style.border == IrValue.Absent) {
            return null
        }

        return ContainerNode(
            direction = direction,
            spacing = addEmptyFramesToGaps(node, emptyFrames, spacing),
            padding = padding,
            alignment = alignment,
            children = mappedChildren,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode),
            style = style,
            isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, isRoot),
            flow = mapFlowLayout(node, direction)
        )
    }

    /**
     * Maps a wrapping Auto Layout frame (`layoutWrap: WRAP`) to a [FlowLayout]. The gap between
     * wrapped lines comes from `counterAxisSpacing`, which Figma omits when it is 0. For example, a
     * horizontal chip group with 8px between rows maps to a flow with 8dp line spacing, like
     * `FlowRow(verticalArrangement = Arrangement.spacedBy(8.dp))`.
     *
     * @param node Figma Auto Layout container.
     * @param direction Mapped main-axis direction of [node].
     * @return [FlowLayout] for a wrapping horizontal or vertical container, or `null` otherwise.
     */
    private fun mapFlowLayout(node: FigmaAutoLayoutNode, direction: IrValue<LayoutDirection>): FlowLayout? {
        if (node.layoutWrap != FigmaLayoutWrap.WRAP) return null
        val axis = direction.knownValue()
        if (axis != LayoutDirection.HORIZONTAL && axis != LayoutDirection.VERTICAL) return null
        return FlowLayout(lineSpacing = mapItemSpacing(node.counterAxisSpacing ?: 0f))
    }

    /**
     * Replaces the zero-size axis of a Figma LINE with its stroke weight. A horizontal line has a
     * bounding box height of 0, but it draws a stroke (for example 1px), which is what the Compose
     * divider's `thickness` sets.
     *
     * @param constraints Constraints normalized from the line's bounding box.
     * @param strokeWeight Stroke weight of the line, or `null` when missing.
     * @return [constraints] where each `FIXED(0dp)` axis becomes `FIXED(strokeWeight)`.
     */
    private fun withLineThickness(constraints: SizingConstraints, strokeWeight: Float?): SizingConstraints {
        val weight = strokeWeight?.takeIf { it.isFinite() && it > 0f } ?: return constraints
        fun IrValue<SizingRule>.thickened(): IrValue<SizingRule> {
            val fixed = knownValue() as? SizingRule.FIXED ?: return this
            val dp = (fixed.measure.knownValue() as? DimensionValue.Literal)?.dp ?: return this
            return if (dp == 0f) IrValue.Known(SizingRule.FIXED(weight)) else this
        }
        return constraints.copy(
            horizontal = constraints.horizontal.thickened(),
            vertical = constraints.vertical.thickened()
        )
    }

    /**
     * Checks visible styling and clipping before a frame or component instance can be opened during matching.
     * Instances count the same as frames, so an unstyled icon instance (for example `Icon/arrow back`
     * holding one vector) can be unwrapped to the Compose `Icon` leaf.
     *
     * @param node Figma frame or instance node inspected for decoration or clipping behavior.
     * @param ignoreFills Skips the fill check, for a fill that is already known to draw nothing visible.
     * @param ignoreCornerRadius Skips the radius check, since a radius draws nothing on a frame without paint or clipping.
     * @return `true` when [node] carries no fill, stroke, corner radius, effect, or effective clipping.
     */
    internal fun isUnstyledFrame(
        node: FigmaAutoLayoutNode,
        ignoreFills: Boolean = false,
        ignoreCornerRadius: Boolean = false
    ): Boolean {
        val (clipsContent, effects) = when (node) {
            is FigmaFrameNode -> node.clipsContent to node.effects
            is FigmaInstanceNode -> node.clipsContent to node.effects
        }
        return !hasEffectiveClipping(node, clipsContent) && effects.isEmpty() &&
            (ignoreFills || node.fills?.none { it.visible } == true) && node.strokes?.none { it.visible } == true &&
            (ignoreCornerRadius || hasNoCornerRadius(node))
    }

    private fun hasNoCornerRadius(node: FigmaAutoLayoutNode): Boolean =
        (node.cornerRadius == null || node.cornerRadius == 0f) && node.rectangleCornerRadii.all { it == 0f }

    /**
     * Returns true when [node] uses [FigmaLayoutPositioning.ABSOLUTE] inside an Auto Layout parent,
     * indicating an overlay child stacked out of main-axis flow order.
     *
     * @param node Sized Figma child node to inspect.
     * @param parentLayoutMode Auto Layout mode of the enclosing parent container.
     * @param isRoot Whether [node] is the root node (root nodes are never overlays).
     * @return `true` when [node] is an absolute overlay inside a `VERTICAL` or `HORIZONTAL` parent.
     */
    internal fun isAbsoluteOverlayInAutoLayout(
        node: FigmaSizedNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean
    ): Boolean = !isRoot &&
        node.layoutPositioning == FigmaLayoutPositioning.ABSOLUTE &&
        (parentLayoutMode == FigmaLayoutMode.VERTICAL || parentLayoutMode == FigmaLayoutMode.HORIZONTAL)

    private fun mapItemSpacing(spacing: Float?): IrValue<Spacing> = when {
        spacing == null -> IrValue.Unknown("Figma item spacing is missing")
        !spacing.isFinite() -> IrValue.Unknown("Figma item spacing is non-finite ($spacing)")
        else -> IrValue.Known(Spacing.Uniform(spacing))
    }

    /**
     * Builds the space inside an Auto Layout frame before its children start: the frame's own padding
     * on each edge, plus the stroke width when the stroke takes space in the layout.
     *
     * Each edge gets the padding and the stroke as two terms, so a missing padding stays unknown and
     * is not hidden by a known stroke. Two literals are summed, e.g. 8dp + 1dp gives 9dp.
     *
     * @param node Auto Layout frame or instance.
     * @return Padding of [node] in IR form.
     */
    private fun autoLayoutPadding(node: FigmaAutoLayoutNode): PaddingValues {
        val strokes = layoutStrokeWidths(node)
        return PaddingEdge.entries.fold(PaddingValues()) { padding, edge ->
            padding
                .withContribution(edge, mapPaddingDimension(ownPadding(node, edge)))
                .withContribution(edge, strokes[edge]?.let(::mapPaddingDimension) ?: IrValue.Absent)
        }
    }

    /** Returns the frame's own padding on [edge]. Alanna compares left-to-right layouts, so START is left. */
    private fun ownPadding(node: FigmaAutoLayoutNode, edge: PaddingEdge): Float? = when (edge) {
        PaddingEdge.TOP -> node.paddingTop
        PaddingEdge.START -> node.paddingLeft
        PaddingEdge.BOTTOM -> node.paddingBottom
        PaddingEdge.END -> node.paddingRight
    }

    /**
     * Returns the stroke width on each edge when `strokesIncludedInLayout` is on and the frame has a
     * visible stroke. The stroke then takes space inside the frame before the padding starts. In
     * Compose, `Modifier.border` takes no space, so the same layout needs the stroke width as extra
     * padding: a chip with 8dp start padding and a 1dp stroke matches `padding(start = 9.dp)`.
     *
     * `individualStrokeWeights` is used when Figma gives it, also without a `strokeWeight`.
     *
     * @param node Auto Layout frame or instance.
     * @return Stroke width per edge, or an empty map when the stroke takes no space.
     */
    private fun layoutStrokeWidths(node: FigmaAutoLayoutNode): Map<PaddingEdge, Float> {
        if (!node.strokesIncludedInLayout || node.strokes?.any { it.visible } != true) return emptyMap()
        val sides = node.individualStrokeWeights
        if (sides != null) {
            return mapOf(
                PaddingEdge.TOP to sides.top,
                PaddingEdge.START to sides.left,
                PaddingEdge.BOTTOM to sides.bottom,
                PaddingEdge.END to sides.right
            )
        }
        val all = node.strokeWeight ?: return emptyMap()
        return PaddingEdge.entries.associateWith { all }
    }

    private fun mapPaddingDimension(value: Float?): IrValue<DimensionValue> =
        mapNonNegative(value, "padding").map { DimensionValue.Literal(it) }
}
