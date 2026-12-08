package alanna.figma.transform

import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaColor
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaStyledNode
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.model.FigmaVectorNode
import alanna.figma.transform.FigmaIrTransformer.isAbsoluteOverlayInAutoLayout
import alanna.figma.transform.FigmaIrTransformer.isUnstyledFrame
import alanna.figma.transform.FigmaStyleMapper.extractLeafTintAndStyle
import alanna.figma.transform.FigmaStyleMapper.extractSubtreeStyle
import alanna.figma.transform.FigmaStyleMapper.mapFillColor
import alanna.figma.transform.FigmaVectorMapper.isVectorDrawing
import kotlin.math.abs

/**
 * Maps Figma vector layers into IR: icon glyphs, vector drawings and boolean operations, including
 * the check whether a drawing only repeats the colour of the layer behind it.
 */
internal object FigmaVectorMapper {

    // One 8-bit step of a colour channel, so two colours that differ only by rounding count as equal.
    private const val ONE_COLOR_STEP = 1f / 255f

    // Shapes that draw a path, so a frame holding them is a picture rather than boxes.
    private val DRAWN_PATH_TYPES = setOf("VECTOR", "LINE", "STAR", "REGULAR_POLYGON", "BOOLEAN_OPERATION")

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
    internal fun mapBooleanOperation(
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
    internal fun isVectorDrawing(node: FigmaAutoLayoutNode, backdrop: FigmaColor?): Boolean {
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
    internal fun isIconGlyph(characters: String): Boolean {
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
    internal fun mapIconGlyph(node: FigmaTextNode, parentLayoutMode: FigmaLayoutMode?): LeafNode = LeafNode(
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
    internal fun mapVectorDrawing(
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
    internal fun backdropFor(node: FigmaStyledNode, inherited: FigmaColor?): FigmaColor? {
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
}
