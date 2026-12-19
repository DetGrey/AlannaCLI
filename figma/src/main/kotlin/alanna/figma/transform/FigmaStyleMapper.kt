package alanna.figma.transform

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.GradientOrientation
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.map
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaInstanceNode
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaint
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaStrokeWeights
import alanna.figma.model.FigmaStyledNode
import alanna.figma.model.FigmaTextAlignHorizontal
import alanna.figma.model.FigmaTextNode
import alanna.figma.model.FigmaTextStyle
import alanna.figma.model.FigmaUnknownNode
import alanna.figma.transform.FigmaStyleMapper.CLIP_OVERFLOW_TOLERANCE_PX
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Reads the styling of Figma layers into IR: fills, strokes, corner radius, clipping, opacity and
 * text typography (FR-07, FR-08).
 */
internal object FigmaStyleMapper {

    private const val CLIP_OVERFLOW_TOLERANCE_PX = 1.0f

    /** Layer types with a corner radius of their own, which Figma leaves out when it is 0. */
    private val SQUARE_BY_DEFAULT_TYPES = setOf("FRAME", "COMPONENT", "COMPONENT_SET", "INSTANCE", "RECTANGLE")

    // A new line or a Unicode line separator in a text layer, e.g. "Line one\nLine two".
    private val LINE_BREAKS = listOf('\n', '\u2028')

    /**
     * Promotes an icon leaf's solid vector fill from [StyleProperties.background] into [LeafNode.tint]
     * so Figma icon colors align 1:1 with Compose `Icon(..., tint = ...)` (mirroring [TextNode.color]).
     */
    internal fun extractLeafTintAndStyle(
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
    internal fun extractSubtreeStyle(node: FigmaNode, dropOwnFill: Boolean = false): StyleProperties {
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
     * Determines whether `clipsContent = true` on [node] actually crops any visible descendant.
     * Returns `true` conservatively when bounds are missing or invalid, when there are no visible
     * sized children, or when any visible child extends beyond the frame's `absoluteBoundingBox`
     * by more than [CLIP_OVERFLOW_TOLERANCE_PX].
     *
     * @param node Figma frame or instance node whose children are checked against its bounds.
     * @param clipsContent The `clipsContent` flag declared on [node].
     * @return `true` if clipping is active and potentially crops content, `false` otherwise.
     */
    internal fun hasEffectiveClipping(node: FigmaAutoLayoutNode, clipsContent: Boolean): Boolean {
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
     * Maps the text alignment that can change where the text is drawn. A single-line text box that
     * grows with its text (`textAutoResize = WIDTH_AND_HEIGHT`) is exactly as wide as its text, so
     * its alignment cannot move the text. It is left [IrValue.Absent], e.g. a one-line heading set
     * to LEFT is not compared with `TextAlign.Center` on a Compose text.
     *
     * @param node Figma text layer.
     * @return The alignment, or [IrValue.Absent] when it has no visible effect.
     */
    internal fun mapEffectiveTextAlign(node: FigmaTextNode): IrValue<TextAlign> {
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

    internal fun mapFontSize(fontSize: Float?): IrValue<Float> = when {
        fontSize == null -> IrValue.Unknown("Figma font size is missing")
        !fontSize.isFinite() -> IrValue.Unknown("Figma font size is non-finite ($fontSize)")
        fontSize < 0f -> IrValue.Unknown("Figma font size is negative ($fontSize)")
        else -> IrValue.Known(fontSize)
    }

    /** Maps the base family when the text does not use per-character style overrides. */
    internal fun mapFontFamily(node: FigmaTextNode): IrValue<String> {
        if (node.characterStyleOverrides.any { it != 0 }) return IrValue.Absent
        val family = node.style?.fontFamily?.trim()
        return if (!family.isNullOrEmpty()) IrValue.Known(family) else IrValue.Absent
    }

    /** Maps explicit design line height to the same nominal scale as the font size. */
    internal fun mapLineHeight(style: FigmaTextStyle?): IrValue<Float> {
        if (style?.lineHeightUnit !in setOf("PIXELS", "FONT_SIZE_%")) return IrValue.Absent
        val height = style?.lineHeightPx
        return if (height != null && height.isFinite() && height > 0f) IrValue.Known(height) else IrValue.Absent
    }

    internal fun mapFontWeight(fontWeight: Float?): IrValue<Int> = when {
        fontWeight == null -> IrValue.Unknown("Figma font weight is missing")
        !fontWeight.isFinite() -> IrValue.Unknown("Figma font weight is non-finite ($fontWeight)")
        fontWeight !in 1f..1000f -> IrValue.Unknown("Figma font weight out of range ($fontWeight)")
        else -> IrValue.Known(fontWeight.roundToInt())
    }

    /**
     * Reads the fill, border, and corner radii for a Figma node.
     *
     * Figma leaves `cornerRadius` out when the corners are square. A frame or rectangle without it
     * therefore has a radius of 0, but only when it paints a fill or a stroke: without paint the
     * corners cannot be seen, e.g. an icon button frame, so the radius is absent. Other layers, such
     * as groups, vectors and ellipses, have no radius of their own, so a missing value is absent there.
     */
    internal fun extractStyle(node: FigmaStyledNode): StyleProperties {
        val background = mapBackground(node.fills)
        val radius = node.cornerRadius
        val effectiveCornerRadius = if (node.rectangleCornerRadii.isNotEmpty()) {
            val radii = (0..3).map { index ->
                toPositiveFloatIrValue(node.rectangleCornerRadii.getOrNull(index), "corner radius")
            }
            IrValue.Known(CornerRadius(radii[0], radii[1], radii[2], radii[3]))
        } else {
            when {
                radius == null && node.type in SQUARE_BY_DEFAULT_TYPES && hasVisiblePaint(node) -> IrValue.Known(CornerRadius.all(0f))
                radius == null -> IrValue.Absent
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

    // A layer paints something when it has a visible fill (colour, gradient or image) or stroke.
    private fun hasVisiblePaint(node: FigmaStyledNode): Boolean =
        node.fills.orEmpty().any { it.visible } || node.strokes.orEmpty().any { it.visible }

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
    internal fun mapFillColor(paints: List<FigmaPaint>?, kind: String = "fill", layerOpacity: Float = 1f): IrValue<ColorValue> {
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
