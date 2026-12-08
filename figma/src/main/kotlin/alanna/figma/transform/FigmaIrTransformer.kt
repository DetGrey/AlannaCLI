package alanna.figma.transform

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.GradientOrientation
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
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaPrimaryAxisAlign
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaStrokeWeights
import alanna.figma.model.FigmaStyledNode
import alanna.figma.model.FigmaTextAlignHorizontal
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaTextStyle
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import alanna.figma.transform.FigmaIrTransformer.CLIP_OVERFLOW_TOLERANCE_PX
import alanna.figma.transform.FigmaIrTransformer.COEXTENSIVE_BOUNDS_TOLERANCE_PX
import alanna.figma.transform.FigmaIrTransformer.collectShadowLayerIds
import alanna.figma.transform.FigmaIrTransformer.isVectorDrawing
import alanna.figma.transform.FigmaIrTransformer.withSurfaceShapeStyle
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.math.abs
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
    // One 8-bit step of a colour channel, so two colours that differ only by rounding count as equal.
    private const val ONE_COLOR_STEP = 1f / 255f
    // Shapes that draw a path, so a frame holding them is a picture rather than boxes.
    private val DRAWN_PATH_TYPES = setOf("VECTOR", "LINE", "STAR", "REGULAR_POLYGON", "BOOLEAN_OPERATION")
    // A new line or a Unicode line separator in a text layer, e.g. "Line one\nLine two".
    private val LINE_BREAKS = listOf('\n', '\u2028')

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
     * Collects the bounding box of every visible layer by layer ID, so a frame without Auto Layout can be
     * compared by where its children sit. Layers inside a hidden frame are skipped.
     *
     * @param root Root of the Figma document or screen.
     * @return Bounds by layer ID for every visible layer with a readable bounding box.
     */
    fun collectDesignBounds(root: FigmaNode): Map<String, DesignBounds> = buildMap {
        val pending = ArrayDeque<FigmaNode>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (!node.visible) continue
            val bounds = (node as? FigmaSizedNode)?.let(::mapBounds)
            if (bounds != null && node.id.isNotBlank()) put(node.id, bounds)
            if (node is FigmaAutoLayoutNode) pending.addAll(node.children.asReversed())
        }
    }

    /**
     * Reads the full bounding box of a layer.
     *
     * @param node Figma layer with an absolute bounding box.
     * @return The box edges, or `null` when the box is missing, not finite, or has a negative size.
     */
    private fun mapBounds(node: FigmaSizedNode): DesignBounds? {
        val box = node.absoluteBoundingBox ?: return null
        val top = box.y ?: return null
        val width = box.width ?: return null
        val height = box.height ?: return null
        if (!box.x.isFinite() || !top.isFinite() || !width.isFinite() || !height.isFinite() || width < 0f || height < 0f) {
            return null
        }
        return DesignBounds(left = box.x, top = top, right = box.x + width, bottom = top + height)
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
     * A vector drawing (see [isVectorDrawing]) is collapsed the same way. When its shapes use more
     * than one colour, the tint is left unknown, because one Compose `Icon` tint cannot be compared
     * with a drawing in several colours.
     *
     * @param node Boolean-operation frame node, or a frame or instance that holds a vector drawing.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @param isRoot Whether [node] is the document root being transformed.
     * @param dropOwnFill Leaves out [node]'s own fill, which only repeats the backdrop colour.
     * @return Collapsed [LeafNode] representing the boolean icon, divider, or image.
     */
    private fun mapBooleanOperation(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean,
        dropOwnFill: Boolean = false
    ): LeafNode {
        val hasImageFill = hasImageFillInSubtree(node)
        val kind = when {
            hasImageFill -> LeafKind.IMAGE
            node.type == "LINE" -> LeafKind.DIVIDER
            else -> LeafKind.ICON
        }
        val subtreeStyle = extractSubtreeStyle(node, dropOwnFill)
        val (singleTint, effectiveStyle) = extractLeafTintAndStyle(kind, subtreeStyle)
        val tint = if (kind == LeafKind.ICON && drawingColors(node).size > 1) {
            IrValue.Unknown("Figma drawing uses more than one colour")
        } else {
            singleTint
        }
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
     * Checks whether [node] is a drawing made of vector shapes, such as an icon instance built from
     * lines, stars and paths. Such a layer is one picture, like a Compose `Icon(painterResource(...))`.
     *
     * The frame or instance must have no Auto Layout and no paint, stroke, radius, effect or clipping of
     * its own. A fill in the same colour as the layer behind it, e.g. an icon box painted in the tab bar's
     * colour, draws nothing visible and is allowed. Every visible layer inside it must be a vector shape or a group or boolean operation of
     * vector shapes, without text or image fill. It needs at least two shapes, and one of them must be a drawn path (a vector, line,
     * star, polygon or boolean operation). A frame that only holds rectangles and ellipses stays a
     * container, because Compose often builds such layers as boxes with a background.
     *
     * @param node Frame or instance to inspect.
     * @param backdrop Solid colour of the nearest painted ancestor, or `null` when it is unknown.
     * @return `true` when [node] can be compared as one icon leaf.
     */
    private fun isVectorDrawing(node: FigmaAutoLayoutNode, backdrop: FigmaColor?): Boolean {
        if (node.layoutMode != null && node.layoutMode != FigmaLayoutMode.NONE) return false
        if (!isUnstyledFrame(node, ignoreFills = fillMatchesBackdrop(node, backdrop))) return false
        val shapes = mutableListOf<FigmaNode>()
        if (!collectDrawingShapes(node.children, shapes)) return false
        // One shape alone is left to the matching step, which opens the frame to its vector.
        return shapes.size >= 2 && shapes.any { it.type in DRAWN_PATH_TYPES }
    }

    /**
     * Checks whether [characters] only holds icon-font glyphs. Icon fonts such as SF Symbols place their
     * symbols in the Unicode Private Use Areas, e.g. `\uDBC0\uDD75`, so such a text draws a symbol and
     * not words. Spaces are ignored.
     *
     * @param characters Text of a Figma text layer.
     * @return `true` when the text has at least one character and all of them are private-use glyphs.
     */
    private fun isIconGlyph(characters: String): Boolean {
        val codePoints = characters.codePoints().toArray().filterNot { Character.isWhitespace(it) }
        return codePoints.isNotEmpty() && codePoints.all { codePoint ->
            codePoint in 0xE000..0xF8FF || codePoint in 0xF0000..0xFFFFD || codePoint in 0x100000..0x10FFFD
        }
    }

    /**
     * Maps an icon-font glyph text to an icon leaf. Its text colour becomes the tint, as Compose
     * `Icon(..., tint = ...)` sets it. A text box that hugs its glyph is measured from the font's line
     * height and not from the symbol, so that size is left unknown.
     *
     * @param node Text layer holding only private-use glyphs.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @return Icon [LeafNode] with the text layer's ID and name.
     */
    private fun mapIconGlyph(node: FigmaTextNode, parentLayoutMode: FigmaLayoutMode?): LeafNode = LeafNode(
        kind = LeafKind.ICON,
        tint = mapFillColor(node.fills, layerOpacity = node.opacity),
        id = node.id,
        name = node.name,
        sourceLocation = null,
        constraints = FigmaConstraintNormalizer.normalizeConstraints(node, parentLayoutMode).let { constraints ->
            constraints.copy(
                horizontal = glyphSize(constraints.horizontal),
                vertical = glyphSize(constraints.vertical)
            )
        },
        style = StyleProperties(),
        isOverlay = isAbsoluteOverlayInAutoLayout(node, parentLayoutMode, false)
    )

    /** Leaves a hugging glyph size unknown, because the text box does not measure the symbol. */
    private fun glyphSize(rule: IrValue<SizingRule>): IrValue<SizingRule> =
        if (rule == IrValue.Known(SizingRule.HUG)) IrValue.Unknown("Icon glyph size follows its font") else rule

    /**
     * Maps a vector drawing (see [isVectorDrawing]) to one icon leaf. A fill that only repeats the
     * backdrop colour is left out, so the leaf takes its tint from the shapes.
     *
     * @param node Frame or instance holding the drawing.
     * @param parentLayoutMode Auto Layout direction of the enclosing parent container.
     * @param backdrop Solid colour of the nearest painted ancestor, or `null` when it is unknown.
     * @return Collapsed icon [LeafNode].
     */
    private fun mapVectorDrawing(
        node: FigmaAutoLayoutNode,
        parentLayoutMode: FigmaLayoutMode?,
        backdrop: FigmaColor?
    ): LeafNode = mapBooleanOperation(
        node = node,
        parentLayoutMode = parentLayoutMode,
        isRoot = false,
        dropOwnFill = fillMatchesBackdrop(node, backdrop)
    )

    /**
     * Returns the solid colour that the children of [node] are drawn on: the node's own opaque solid
     * fill, or [inherited] when the node paints nothing.
     *
     * @param node Container whose children are mapped next.
     * @param inherited Backdrop colour of [node] itself.
     * @return The children's backdrop colour, or `null` when the node paints a gradient, an image or a
     * see-through colour.
     */
    private fun backdropFor(node: FigmaStyledNode, inherited: FigmaColor?): FigmaColor? {
        val paints = node.fills.orEmpty().filter { it.visible }
        if (paints.isEmpty()) return inherited
        val paint = paints.singleOrNull() ?: return null
        val color = paint.color ?: return null
        val opaque = paint.type == FigmaPaintType.SOLID && paint.opacity >= 1f && (color.a ?: 1f) >= 1f
        return if (opaque) color else null
    }

    /**
     * Checks whether every visible fill of [node] is a solid paint in the [backdrop] colour.
     *
     * @return `false` when [node] has no visible fill or when [backdrop] is unknown.
     */
    private fun fillMatchesBackdrop(node: FigmaAutoLayoutNode, backdrop: FigmaColor?): Boolean {
        if (backdrop == null) return false
        val paints = node.fills.orEmpty().filter { it.visible }
        return paints.isNotEmpty() && paints.all { paint ->
            val color = paint.color
            paint.type == FigmaPaintType.SOLID && paint.opacity >= 1f && color != null &&
                sameChannel(color.r, backdrop.r) && sameChannel(color.g, backdrop.g) &&
                sameChannel(color.b, backdrop.b) && sameChannel(color.a ?: 1f, backdrop.a ?: 1f)
        }
    }

    /** Compares two colour channels (0 to 1) to within one 8-bit step. */
    private fun sameChannel(a: Float?, b: Float?): Boolean =
        a != null && b != null && abs(a - b) <= ONE_COLOR_STEP

    /**
     * Adds the visible vector shapes below [children] to [shapes].
     *
     * @return `false` when a visible layer is not part of a vector drawing, e.g. a text or an image fill.
     */
    private fun collectDrawingShapes(children: List<FigmaNode>, shapes: MutableList<FigmaNode>): Boolean {
        for (child in children) {
            if (!child.visible) continue
            when (child) {
                is FigmaVectorNode -> {
                    if (child.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }) return false
                    shapes.add(child)
                }
                // A boolean operation such as `Subtract` draws one path from its parts.
                is FigmaFrameNode if child.type == "BOOLEAN_OPERATION" -> {
                    if (hasImageFillInSubtree(child)) return false
                    shapes.add(child)
                }
                // A group only gathers shapes, e.g. `Group 394` holding three rectangles.
                is FigmaFrameNode if child.type == "GROUP" -> {
                    if (!collectDrawingShapes(child.children, shapes)) return false
                }

                else -> return false
            }
        }
        return true
    }

    /**
     * Collects the distinct visible solid colours that the shapes of a drawing use for fill or stroke.
     *
     * @param node Collapsed drawing or boolean operation.
     * @return Distinct colours, compared as RGBA.
     */
    private fun drawingColors(node: FigmaNode): Set<List<Float?>> {
        val colors = mutableSetOf<List<Float?>>()
        fun visit(current: FigmaNode) {
            if (!current.visible) return
            if (current is FigmaVectorNode) {
                (current.fills.orEmpty() + current.strokes.orEmpty())
                    .filter { it.visible && it.type == FigmaPaintType.SOLID }
                    .mapNotNullTo(colors) { paint ->
                        paint.color?.let { listOf(it.r, it.g, it.b, (it.a ?: 1f) * paint.opacity) }
                    }
            }
            if (current is FigmaAutoLayoutNode) current.children.forEach(::visit)
        }
        visit(node)
        return colors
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
    private fun extractSubtreeStyle(node: FigmaNode, dropOwnFill: Boolean = false): StyleProperties {
        val ownStyle = extractDirectNodeStyle(node)
        val directStyle = if (dropOwnFill) ownStyle.copy(background = IrValue.Absent) else ownStyle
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
     * @param backdrop Solid colour of the nearest painted ancestor, or `null` when it is unknown.
     * @return Canonical [LayoutNode], or `null` if [node] is pruned (e.g., empty unstyled non-root container).
     */
    private fun mapNode(
        node: FigmaNode,
        parentLayoutMode: FigmaLayoutMode?,
        isRoot: Boolean = false,
        backdrop: FigmaColor? = null
    ): LayoutNode? = when (node) {
        is FigmaFrameNode -> {
            val hasImageFill = node.fills.orEmpty().any { it.visible && it.type == FigmaPaintType.IMAGE }
            when {
                node.type == "BOOLEAN_OPERATION" -> mapBooleanOperation(node, parentLayoutMode, isRoot)
                !isRoot && isVectorDrawing(node, backdrop) -> mapVectorDrawing(node, parentLayoutMode, backdrop)
                node.children.isEmpty() && hasImageFill -> mapLeafImage(node, parentLayoutMode, isRoot)
                else -> mapContainer(node, parentLayoutMode, isRoot, backdrop)
            }
        }

        is FigmaInstanceNode -> if (!isRoot && isVectorDrawing(node, backdrop)) {
            mapVectorDrawing(node, parentLayoutMode, backdrop)
        } else {
            mapContainer(node, parentLayoutMode, isRoot, backdrop)
        }

        is FigmaTextNode -> if (!isRoot && isIconGlyph(node.characters)) {
            mapIconGlyph(node, parentLayoutMode)
        } else TextNode(
            text = node.characters,
            fontSizeSp = mapFontSize(node.style?.fontSize),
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
                if (child.visible) mapNode(child, parentLayoutMode, backdrop = backdrop) else null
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
        val visible = node.children.filter { it.visible }
        val mapped = mutableListOf<LayoutNode>()
        var index = 0
        while (index < visible.size) {
            val child = visible[index]
            val shape = child as? FigmaVectorNode
            val shapeBox = shape?.absoluteBoundingBox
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
            shape.fills.orEmpty().none { it.visible && it.type == FigmaPaintType.IMAGE } &&
            !isCoextensiveBounds(shape.absoluteBoundingBox, parent.absoluteBoundingBox)

    /**
     * Checks whether the bounding box of [layer] lies inside [box], allowing [COEXTENSIVE_BOUNDS_TOLERANCE_PX].
     */
    private fun liesInside(layer: FigmaNode, box: FigmaBoundingBox): Boolean {
        val inner = (layer as? FigmaSizedNode)?.absoluteBoundingBox ?: return false
        val top = box.y ?: return false
        val width = box.width ?: return false
        val height = box.height ?: return false
        val innerTop = inner.y ?: return false
        val innerWidth = inner.width ?: return false
        val innerHeight = inner.height ?: return false
        val tolerance = COEXTENSIVE_BOUNDS_TOLERANCE_PX
        return inner.x >= box.x - tolerance && innerTop >= top - tolerance &&
            inner.x + innerWidth <= box.x + width + tolerance &&
            innerTop + innerHeight <= top + height + tolerance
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
     * surface (see [collectShadowLayerIds]), so its paint is compared on the frame instead.
     *
     * @param node Container being mapped.
     * @param style Style read from [node] itself.
     * @return [style] with the surface shape's background, corner and border, or [style] unchanged.
     */
    private fun withSurfaceShapeStyle(node: FigmaAutoLayoutNode, style: StyleProperties): StyleProperties {
        if (node.fills?.any { it.visible } == true || node.children.size < 2) return style
        val shape = node.children.first() as? FigmaVectorNode ?: return style
        if (!shape.visible || shape.type !in SURFACE_BACKGROUND_SHAPE_TYPES) return style
        if (!isCoextensiveBounds(shape.absoluteBoundingBox, node.absoluteBoundingBox)) return style
        val surface = shapeStyle(shape)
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
        val childBackdrop = backdropFor(node, backdrop)
        val mappedChildren = if (direction is IrValue.Unknown) {
            mapFreeChildren(node, childBackdrop)
        } else {
            node.children.mapNotNull { child ->
                if (child.visible) mapNode(child, parentLayoutMode = node.layoutMode, backdrop = childBackdrop) else null
            }
        }
        val style = withSurfaceShapeStyle(node, extractStyle(node))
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
     * @param ignoreFills Skips the fill check, for a fill that is already known to draw nothing visible.
     * @return `true` when [node] carries no fill, stroke, corner radius, effect, or effective clipping.
     */
    private fun isUnstyledFrame(node: FigmaAutoLayoutNode, ignoreFills: Boolean = false): Boolean {
        val (clipsContent, effects) = when (node) {
            is FigmaFrameNode -> node.clipsContent to node.effects
            is FigmaInstanceNode -> node.clipsContent to node.effects
        }
        return !hasEffectiveClipping(node, clipsContent) && effects.isEmpty() &&
            (ignoreFills || node.fills?.none { it.visible } == true) && node.strokes?.none { it.visible } == true &&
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
     * Maps the text alignment that can change where the text is drawn. A single-line text box that
     * grows with its text (`textAutoResize = WIDTH_AND_HEIGHT`) is exactly as wide as its text, so
     * its alignment cannot move the text. It is left [IrValue.Absent], e.g. a one-line heading set
     * to LEFT is not compared with `TextAlign.Center` on a Compose text.
     *
     * @param node Figma text layer.
     * @return The alignment, or [IrValue.Absent] when it has no visible effect.
     */
    private fun mapEffectiveTextAlign(node: FigmaTextNode): IrValue<TextAlign> {
        val hugsText = node.style?.textAutoResize == "WIDTH_AND_HEIGHT"
        if (hugsText && LINE_BREAKS.none { it in node.characters }) return IrValue.Absent
        return mapTextAlign(node.style?.textAlignHorizontal)
    }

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
        val background = mapBackground(node.fills)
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
                color,
                strokeEdges(node.individualStrokeWeights)
            ))
        }

        return StyleProperties(
            background = background,
            cornerRadius = effectiveCornerRadius,
            border = border,
            elevationDp = IrValue.Unknown("Figma effects do not specify Compose elevation"),
            clipsContent = when (node) {
                is FigmaFrameNode -> hasEffectiveClipping(node, node.clipsContent)
                is FigmaInstanceNode -> hasEffectiveClipping(node, node.clipsContent)
                else -> false
            }
        )
    }

    /**
     * Reads which edges a stroke is drawn on. A cell with `bottom = 0.5` and the other sides at `0`
     * gives `{BOTTOM}`. Left and right are read as start and end, as all layouts are read left to right.
     *
     * @param weights Per-side stroke widths of the layer, or `null` when all sides share one width.
     * @return The stroked edges, or `null` when the stroke is drawn on all four edges.
     */
    private fun strokeEdges(weights: FigmaStrokeWeights?): Set<PaddingEdge>? {
        weights ?: return null
        val edges = buildSet {
            if (weights.top > 0f) add(PaddingEdge.TOP)
            if (weights.left > 0f) add(PaddingEdge.START)
            if (weights.bottom > 0f) add(PaddingEdge.BOTTOM)
            if (weights.right > 0f) add(PaddingEdge.END)
        }
        return edges.takeUnless { it.size == PaddingEdge.entries.size }
    }

    /**
     * Maps a layer's fills to a background. A single linear gradient that runs exactly from top to
     * bottom or from left to right becomes a [BackgroundStyle.Gradient], like Compose
     * `Brush.verticalGradient(...)`. Any other gradient direction stays unknown. Other fills are read as
     * one solid colour.
     *
     * @param paints The layer's fills.
     * @return The background, [IrValue.Absent] without visible fills, or [IrValue.Unknown].
     */
    private fun mapBackground(paints: List<FigmaPaint>?): IrValue<BackgroundStyle> {
        val paint = paints?.singleOrNull { it.visible }
        if (paint?.type != FigmaPaintType.GRADIENT_LINEAR) return mapFillColor(paints).map { BackgroundStyle.Solid(it) }
        val start = paint.gradientHandlePositions.getOrNull(0)
            ?: return IrValue.Unknown("Linear gradient start is missing")
        val end = paint.gradientHandlePositions.getOrNull(1)
            ?: return IrValue.Unknown("Linear gradient end is missing")
        val orientation = when {
            abs(start.x - end.x) < 0.001f && abs(start.y) < 0.001f &&
                abs(end.y - 1f) < 0.001f -> GradientOrientation.VERTICAL
            abs(start.y - end.y) < 0.001f && abs(start.x) < 0.001f &&
                abs(end.x - 1f) < 0.001f -> GradientOrientation.HORIZONTAL
            else -> return IrValue.Unknown("Linear gradient is not vertical or horizontal")
        }
        val offsets = paint.gradientStops.map { it.position }
        if (offsets.size < 2 || offsets.any { it !in 0f..1f } ||
            offsets.zipWithNext().any { (first, second) -> first > second }
        ) return IrValue.Unknown("Linear gradient stops are incomplete")
        val colors = paint.gradientStops.map {
            val color = it.color.toArgbHex(paint.opacity)
                ?: return IrValue.Unknown("Linear gradient color is incomplete")
            ColorValue.Literal(color)
        }
        return IrValue.Known(BackgroundStyle.Gradient(colors, orientation, offsets))
    }

    /**
     * Reads one visible solid fill as a color.
     * An empty list confirms absence. Missing or unreadable fill data stays unknown.
     *
     * @param paints The node's fills or strokes.
     * @param kind Word used in the unknown-value reason, e.g. `fill` or `stroke`.
     * @param layerOpacity The node's own opacity, multiplied into the paint alpha as Figma draws it.
     * @return The solid color, [IrValue.Absent] when there is no visible paint, or [IrValue.Unknown].
     */
    private fun mapFillColor(paints: List<FigmaPaint>?, kind: String = "fill", layerOpacity: Float = 1f): IrValue<ColorValue> {
        // An empty list confirms absence. Missing data does not tell us whether there was a fill.
        val visible = paints?.filter { it.visible } ?: return IrValue.Unknown("Figma did not provide ${kind}s")
        if (visible.isEmpty()) return IrValue.Absent
        if (visible.size > 1) return IrValue.Unknown("Multiple Figma ${kind}s")
        return extractFirstSolidColor(visible, layerOpacity).knownOrUnknown("Figma $kind is not a readable solid color")
    }

    /**
     * Extracts the first visible solid fill color in normalized `#AARRGGBB` format from [paints].
     *
     * @param paints List of Figma paint layers attached to a node.
     * @param layerOpacity The node's own opacity, multiplied with the paint opacity.
     * @return Normalized [ColorValue.Literal] for the first visible solid color, or `null` if none applies.
     */
    private fun extractFirstSolidColor(paints: List<FigmaPaint>, layerOpacity: Float = 1f): ColorValue.Literal? {
        val solidPaint = paints.firstOrNull { it.visible && it.type == FigmaPaintType.SOLID && it.color != null }
            ?: return null
        return solidPaint.color?.toArgbHex(solidPaint.opacity * layerOpacity)?.let { ColorValue.Literal(it) }
    }
}
