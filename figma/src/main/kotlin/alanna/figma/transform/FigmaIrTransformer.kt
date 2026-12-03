package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.CornerRadius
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
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import alanna.core.ir.map
import alanna.core.ir.transform.RoundingGranularity
import alanna.core.ir.transform.roundSubpixels
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaPrimaryAxisAlign
import kotlin.math.abs
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaStyledNode
import alanna.figma.model.FigmaTextAlignHorizontal
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaTextStyle
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.math.roundToInt

/**
 * Transforms raw Figma AST trees ([FigmaNode]) into normalized canonical IR trees ([LayoutNode])
 * in accordance with Parr Pattern 10 & Pattern 15 (FR-06, FR-07, FR-08).
 */
object FigmaIrTransformer {
    // Figma exports a faint paint beneath some shadows so the effect has a shape to follow.
    private const val MAX_SHADOW_FILL_ALPHA = 0.005f
    private const val CLIP_OVERFLOW_TOLERANCE_PX = 1.0f
    private const val COEXTENSIVE_BOUNDS_TOLERANCE_PX = 0.9f
    private val SURFACE_BACKGROUND_SHAPE_TYPES = setOf("RECTANGLE", "ELLIPSE")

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
     * Collects original section measurements and frame information by layer ID.
     */
    fun collectDesignSectionHints(root: FigmaNode): Map<String, DesignSectionHints> = buildMap {
        val pending = ArrayDeque<FigmaNode>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val source = pending.removeLast()
            if (source is FigmaVectorNode && source.visible && source.type == "VECTOR" && source.effects.isEmpty()) {
                val width = extractValidDimensionDp(source.absoluteRenderBounds?.width)
                val height = extractValidDimensionDp(source.absoluteRenderBounds?.height)
                if (width != null && height != null) {
                    put(source.id, DesignSectionHints(null, false, widthDp = width, heightDp = height, isVectorDrawing = true))
                }
            }
            val node = source as? FigmaAutoLayoutNode ?: continue
            if (!node.visible) continue
            val bounds = mapVerticalBounds(node)
            val isUndecorated = isUnstyledFrame(node)
            val shadowIds = collectShadowLayerIds(node)
            val widthDp = extractValidDimensionDp(node.absoluteBoundingBox?.width)
            val heightDp = extractValidDimensionDp(node.absoluteBoundingBox?.height)
            if (node.id.isNotBlank() &&
                (bounds != null || isUndecorated || shadowIds.isNotEmpty() || widthDp != null || heightDp != null)
            ) {
                put(node.id, DesignSectionHints(bounds, isUndecorated, shadowIds, widthDp, heightDp))
            }
            pending.addAll(node.children.asReversed())
        }
    }

    /**
     * Returns [value] when it is finite and non-negative, or `null` otherwise.
     *
     * @param value Raw bounding-box dimension from Figma JSON.
     * @return Valid non-negative dp dimension or `null`.
     */
    private fun extractValidDimensionDp(value: Float?): Float? {
        if (value == null || !value.isFinite() || value < 0f) return null
        return value
    }

    /**
     * Finds absolute shadow rectangles and full-bleed first-child surface shapes (such as button
     * background circles/rectangles on an unfilled parent frame) that belong to the enclosing surface.
     */
    private fun collectShadowLayerIds(parent: FigmaAutoLayoutNode): Set<String> {
        val bounds = parent.absoluteBoundingBox ?: return emptySet()
        if (bounds.width == null || bounds.height == null || bounds.y == null) return emptySet()
        val parentHasVisibleFill = parent.fills?.any { it.visible } == true
        return buildSet {
            parent.children.forEachIndexed { index, child ->
                if (child !is FigmaVectorNode || !isCoextensiveBounds(child.absoluteBoundingBox, bounds)) {
                    return@forEachIndexed
                }
                val isShadow = isShadowRectangle(child) && (
                    child.name.endsWith(":shadow") ||
                        (child.cornerRadius == parent.cornerRadius &&
                            child.rectangleCornerRadii == parent.rectangleCornerRadii)
                    )
                val isSurfaceBackgroundShape = index == 0 &&
                    parent.children.size >= 2 &&
                    !parentHasVisibleFill &&
                    child.id.isNotBlank() &&
                    child.visible &&
                    child.type in SURFACE_BACKGROUND_SHAPE_TYPES
                if (isShadow || isSurfaceBackgroundShape) {
                    add(child.id)
                }
            }
        }
    }

    /**
     * Returns `true` when [child] and [parent] share the same bounding box within [tolerancePx]
     * on all four coordinates (`x`, `y`, `width`, `height`).
     */
    private fun isCoextensiveBounds(
        child: FigmaBoundingBox?,
        parent: FigmaBoundingBox?,
        tolerancePx: Float = COEXTENSIVE_BOUNDS_TOLERANCE_PX
    ): Boolean {
        if (child == null || parent == null) return false
        val cy = child.y ?: return false
        val py = parent.y ?: return false
        val cw = child.width ?: return false
        val ch = child.height ?: return false
        val pw = parent.width ?: return false
        val ph = parent.height ?: return false
        return abs(child.x - parent.x) <= tolerancePx &&
            abs(cy - py) <= tolerancePx &&
            abs(cw - pw) <= tolerancePx &&
            abs(ch - ph) <= tolerancePx
    }

    /**
     * Confirms that the rectangle is an overlay with drop shadows and no appreciable visible paint.
     */
    private fun isShadowRectangle(node: FigmaVectorNode): Boolean {
        if (node.id.isBlank() || !node.visible || node.type != "RECTANGLE" ||
            node.layoutPositioning != FigmaLayoutPositioning.ABSOLUTE
        ) return false
        if (node.strokes?.none { it.visible } != true) return false
        val fills = node.fills ?: return false
        if (fills.any { fill -> fill.visible && (fill.type != FigmaPaintType.SOLID ||
                (fill.color?.a ?: 1f) * fill.opacity !in 0f..MAX_SHADOW_FILL_ALPHA)
        }) return false
        val visibleEffects = node.effects.map { it as? JsonObject ?: return false }
            .filter { (it["visible"] as? JsonPrimitive)?.booleanOrNull != false }
        return visibleEffects.isNotEmpty() &&
            visibleEffects.all { (it["type"] as? JsonPrimitive)?.content == "DROP_SHADOW" }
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
            !(node.children.isEmpty() && node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE })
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
        is FigmaAutoLayoutNode -> node.visible && (node.hasAutoLayout || node.children.any { containsAnyAutoLayout(it) })
        is FigmaUnknownNode -> node.visible && node.children.any { containsAnyAutoLayout(it) }
        else -> false
    }

    /**
     * Checks whether [node] or any of its visible descendants carries an image fill.
     *
     * @param node Root of the collapsed subtree to scan.
     * @return `true` if any visible paint uses [FigmaPaintType.IMAGE].
     */
    private fun hasImageFillInSubtree(node: FigmaNode): Boolean = when (node) {
        is FigmaAutoLayoutNode -> node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE } ||
            node.children.any { it.visible && hasImageFillInSubtree(it) }
        is FigmaVectorNode -> node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
        is FigmaUnknownNode -> node.children.any { it.visible && hasImageFillInSubtree(it) }
        else -> false
    }

    /**
     * Maps a boolean operation into a single canonical [LeafNode].
     * Child vector paths and union layers represent drawing segments of the shape rather than layout children.
     *
     * @param node Boolean-operation frame node in Figma.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @param isRoot Whether [node] is the document root being transformed.
     * @return Collapsed [LeafNode] representing the boolean icon, divider, or image.
     */
    private fun mapBooleanOperation(
        node: FigmaFrameNode,
        parentLayoutMode: FigmaLayoutMode?,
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
     * @return Canonical [LayoutNode], or `null` if [node] is pruned (e.g., empty unstyled non-root container).
     */
    private fun mapNode(
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean = false
    ): LayoutNode? = when (node) {
        is FigmaFrameNode -> {
            val hasImageFill = node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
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
            fontFamily = mapFontFamily(node),
            lineHeightSp = mapLineHeight(node.style),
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
            val hasImageFill = node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
            val kind = when {
                hasImageFill -> LeafKind.IMAGE
                node.type == "VECTOR" -> LeafKind.ICON
                node.type == "LINE" -> LeafKind.DIVIDER
                else -> LeafKind.GENERIC
            }
            val (tint, effectiveStyle) = extractLeafTintAndStyle(kind, extractStyle(node))
            val constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode)
            LeafNode(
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
     *
     * @param node Auto Layout container frame or component instance in Figma.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container, or `null` at root.
     * @param isRoot Whether [node] is the root screen container.
     * @return Mapped [ContainerNode], or `null` when pruned.
     */
    private fun mapContainer(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean = false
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
            else -> IrValue.Known(PaddingValues()
                .withContribution(PaddingEdge.TOP, mapPaddingDimension(node.paddingTop))
                .withContribution(PaddingEdge.START, mapPaddingDimension(node.paddingLeft))
                .withContribution(PaddingEdge.BOTTOM, mapPaddingDimension(node.paddingBottom))
                .withContribution(PaddingEdge.END, mapPaddingDimension(node.paddingRight)))
        }

        val alignment = FigmaConstraintNormalizer.normalizeAlignment(
            primaryAxisAlignItems = node.primaryAxisAlignItems,
            counterAxisAlignItems = node.counterAxisAlignItems,
            hasLayout = node.layoutMode != null && node.layoutMode != FigmaLayoutMode.NONE && direction is IrValue.Known
        )

        // Filter out hidden elements (visible = false) promptly during ingestion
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
     * Keeps the original top and bottom edges when both can be used to order sections.
     */
    private fun mapVerticalBounds(node: FigmaSizedNode): DesignVerticalBounds? {
        val box = node.absoluteBoundingBox ?: return null
        val top = box.y ?: return null
        val bottom = top + (box.height ?: return null)
        if (!top.isFinite() || !bottom.isFinite() || bottom <= top) return null
        return DesignVerticalBounds(top, bottom)
    }

    /**
     * Checks visible styling and clipping before a frame or component instance can be opened during matching.
     * Instances count the same as frames, so an unstyled icon instance (for example `Icon/arrow back`
     * holding one vector) can be unwrapped to the Compose `Icon` leaf.
     *
     * @param node Figma frame or instance node inspected for decoration or clipping behavior.
     * @return `true` when [node] carries no fill, stroke, corner radius, effect, or effective clipping.
     */
    private fun isUnstyledFrame(node: FigmaAutoLayoutNode): Boolean {
        val (clipsContent, effects) = when (node) {
            is FigmaFrameNode -> node.clipsContent to node.effects
            is FigmaInstanceNode -> node.clipsContent to node.effects
        }
        return !hasEffectiveClipping(node, clipsContent) && effects.isEmpty() &&
            node.fills?.none { it.visible } == true && node.strokes?.none { it.visible } == true &&
            (node.cornerRadius == null || node.cornerRadius == 0f) &&
            node.rectangleCornerRadii.all { it == 0f }
    }

    /**
     * Determines whether `clipsContent = true` on [node] actually crops any visible descendant.
     * Returns `true` conservatively when bounds are missing or invalid, when there are no visible
     * sized children, or when any visible child extends beyond the frame's `absoluteBoundingBox`
     * by more than [CLIP_OVERFLOW_TOLERANCE_PX].
     *
     * @param node Figma frame or instance node whose children are checked against its bounds.
     * @param clipsContent The `clipsContent` flag declared on [node].
     * @return `true` if clipping is active and potentially crops content, `false` otherwise.
     */
    private fun hasEffectiveClipping(node: FigmaAutoLayoutNode, clipsContent: Boolean): Boolean {
        if (!clipsContent) return false
        val parentBox = node.absoluteBoundingBox ?: return true
        val px = parentBox.x
        val py = parentBox.y ?: return true
        val pw = parentBox.width ?: return true
        val ph = parentBox.height ?: return true
        if (!px.isFinite() || !py.isFinite() || !pw.isFinite() || !ph.isFinite() || pw < 0f || ph < 0f) {
            return true
        }

        val visibleChildren = node.children.filter { it.visible }
        if (visibleChildren.isEmpty()) return true

        for (child in visibleChildren) {
            val sized = child as? FigmaSizedNode ?: return true
            val childBox = sized.absoluteBoundingBox ?: return true
            val cx = childBox.x
            val cy = childBox.y ?: return true
            val cw = childBox.width ?: return true
            val ch = childBox.height ?: return true
            if (!cx.isFinite() || !cy.isFinite() || !cw.isFinite() || !ch.isFinite() || cw < 0f || ch < 0f) {
                return true
            }
            if (cx < px - CLIP_OVERFLOW_TOLERANCE_PX ||
                cy < py - CLIP_OVERFLOW_TOLERANCE_PX ||
                cx + cw > px + pw + CLIP_OVERFLOW_TOLERANCE_PX ||
                cy + ch > py + ph + CLIP_OVERFLOW_TOLERANCE_PX
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Returns true when [node] uses [FigmaLayoutPositioning.ABSOLUTE] inside an Auto Layout parent,
     * indicating an overlay child stacked out of main-axis flow order.
     *
     * @param node Sized Figma child node to inspect.
     * @param parentLayoutMode Auto Layout mode of the enclosing parent container.
     * @param isRoot Whether [node] is the root node (root nodes are never overlays).
     * @return `true` when [node] is an absolute overlay inside a `VERTICAL` or `HORIZONTAL` parent.
     */
    private fun isAbsoluteOverlayInAutoLayout(
        node: FigmaSizedNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean
    ): Boolean = !isRoot &&
        node.layoutPositioning == FigmaLayoutPositioning.ABSOLUTE &&
        (parentLayoutMode == FigmaLayoutMode.VERTICAL || parentLayoutMode == FigmaLayoutMode.HORIZONTAL)

    /**
     * Maps Figma [FigmaTextAlignHorizontal] enum values to canonical [TextAlign].
     *
     * @param align Horizontal text alignment token from `FigmaTextStyle`.
     * @return [IrValue.Known] holding the mapped [TextAlign], or [IrValue.Unknown] when missing or unsupported.
     */
    private fun mapTextAlign(align: FigmaTextAlignHorizontal?): IrValue<TextAlign> = when (align) {
        FigmaTextAlignHorizontal.LEFT -> TextAlign.LEFT
        FigmaTextAlignHorizontal.CENTER -> TextAlign.CENTER
        FigmaTextAlignHorizontal.RIGHT -> TextAlign.RIGHT
        FigmaTextAlignHorizontal.JUSTIFIED -> TextAlign.JUSTIFY
        FigmaTextAlignHorizontal.UNKNOWN, null -> null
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

    /** Maps the base family when the text does not use per-character style overrides. */
    private fun mapFontFamily(node: FigmaTextNode): IrValue<String> {
        if (node.characterStyleOverrides.any { it != 0 }) return IrValue.Absent
        val family = node.style?.fontFamily?.trim()
        return if (!family.isNullOrEmpty()) IrValue.Known(family) else IrValue.Absent
    }

    /** Maps explicit design line height to the same nominal scale as the font size. */
    private fun mapLineHeight(style: FigmaTextStyle?): IrValue<Float> {
        if (style?.lineHeightUnit !in setOf("PIXELS", "FONT_SIZE_%")) return IrValue.Absent
        val height = style?.lineHeightPx
        return if (height != null && height.isFinite() && height > 0f) IrValue.Known(height) else IrValue.Absent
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

    /**
     * Extracts the first visible solid fill color in normalized `#AARRGGBB` format from [paints].
     *
     * @param paints List of Figma paint layers attached to a node.
     * @return Normalized [ColorValue.Literal] for the first visible solid color, or `null` if none applies.
     */
    private fun extractFirstSolidColor(paints: List<FigmaPaint>): ColorValue.Literal? {
        val solidPaint = paints.firstOrNull { it.visible && it.type == FigmaPaintType.SOLID && it.color != null }
            ?: return null
        return solidPaint.color?.toArgbHex(solidPaint.opacity)?.let { ColorValue.Literal(it) }
    }
}
