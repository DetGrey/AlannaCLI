package alanna.penpot.transform

import alanna.core.ir.ColorValue
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.knownValue
import alanna.penpot.model.PenpotFlexDir
import alanna.penpot.model.PenpotNode
import alanna.penpot.model.PenpotShape
import alanna.penpot.model.PenpotShapeType

/**
 * Collapses unstyled non-layout Penpot vector icon frames/groups (for example `Icon / Person` ->
 * `group` -> `path` shapes) into a single canonical [LeafNode] of [LeafKind.ICON], mirroring
 * `FigmaVectorMapper`.
 */
internal object PenpotVectorMapper {

    private val DRAWN_PATH_TYPES = setOf(
        PenpotShapeType.PATH,
        PenpotShapeType.BOOL,
        PenpotShapeType.SVG_RAW
    )

    private val PRIMITIVE_VECTOR_TYPES = setOf(
        PenpotShapeType.PATH,
        PenpotShapeType.BOOL,
        PenpotShapeType.SVG_RAW,
        PenpotShapeType.RECT,
        PenpotShapeType.CIRCLE
    )

    /**
     * Returns `true` when [node] is an unstyled non-layout frame or group whose visible descendants
     * consist exclusively of vector/primitive shapes (no text or image fills) and include at least
     * one drawn path (`path`, `bool`, or `svg-raw`).
     *
     * Frames with their own visible fill, stroke, corner radius, shadow, or clipping stay containers
     * so decorated icon badges or buttons are never collapsed away.
     */
    internal fun isVectorDrawing(node: PenpotNode): Boolean {
        val shape = node.shape
        if (shape.shapeType != PenpotShapeType.FRAME && shape.shapeType != PenpotShapeType.GROUP) {
            return false
        }
        if (shape.layoutType != null || !shape.isUnstyledFrame(ignoreCornerRadius = false)) {
            return false
        }
        val shapes = mutableListOf<PenpotShape>()
        if (!collectDrawingShapes(node.children, shapes)) return false
        return shapes.isNotEmpty() && shapes.any { it.shapeType in DRAWN_PATH_TYPES }
    }

    /**
     * Maps a recognized vector drawing [node] into a single [LeafNode] of [LeafKind.ICON].
     *
     * When all visible vector shapes share one color, that color becomes `tint` (preserving any
     * `appliedTokens` name); when multiple distinct colors are present, `tint` is marked unknown.
     */
    internal fun mapVectorDrawing(
        node: PenpotNode,
        parentFlexDir: PenpotFlexDir?,
        isOverlay: Boolean
    ): LeafNode {
        val shapes = mutableListOf<PenpotShape>()
        collectDrawingShapes(node.children, shapes)
        val tint = resolveDrawingTint(shapes)
        return LeafNode(
            kind = LeafKind.ICON,
            tint = tint,
            id = node.id,
            name = node.name,
            sourceLocation = null,
            constraints = PenpotConstraintNormalizer.normalizeConstraints(node.shape, parentFlexDir),
            style = StyleProperties(),
            isOverlay = isOverlay
        )
    }

    private fun collectDrawingShapes(children: List<PenpotNode>, shapes: MutableList<PenpotShape>): Boolean {
        for (child in children) {
            if (!child.isVisible) continue
            val shape = child.shape
            when (shape.shapeType) {
                in PRIMITIVE_VECTOR_TYPES -> {
                    if (shape.fills.hasVisibleImage()) return false
                    shapes.add(shape)
                }
                PenpotShapeType.GROUP if shape.layoutType == null -> {
                    if (!collectDrawingShapes(child.children, shapes)) return false
                }
                else -> return false
            }
        }
        return true
    }

    private fun resolveDrawingTint(shapes: List<PenpotShape>): IrValue<ColorValue> {
        val colorsByHex = linkedMapOf<String, ColorValue>()
        for (shape in shapes) {
            collectShapeColors(shape, colorsByHex)
        }
        return when {
            colorsByHex.isEmpty() -> IrValue.Absent
            colorsByHex.size > 1 -> IrValue.Unknown("Penpot drawing uses more than one colour")
            else -> IrValue.Known(colorsByHex.values.first())
        }
    }

    private fun collectShapeColors(shape: PenpotShape, colorsByHex: MutableMap<String, ColorValue>) {
        val fillColor = PenpotStyleMapper.mapFillColor(
            fills = shape.fills,
            layerOpacity = shape.opacity,
            fillTokenName = shape.appliedTokens["fill"]
        )
        if (fillColor is IrValue.Known) {
            val hex = fillColor.value.hexValue.knownValue()
            if (hex != null) colorsByHex.putIfAbsent(hex, fillColor.value)
        }
        val stroke = shape.strokes.firstOrNull { it.isVisibleStroke() } ?: return
        val strokeHex = PenpotStyleMapper.formatColorHex(stroke.strokeColor, (stroke.strokeOpacity ?: 1f) * shape.opacity)
            ?: return
        val strokeToken = shape.appliedTokens["strokeColor"]?.trim()
        val strokeValue = if (!strokeToken.isNullOrEmpty()) {
            ColorValue.TokenRef(name = strokeToken, resolvedHex = IrValue.Known(strokeHex))
        } else {
            ColorValue.Literal(strokeHex)
        }
        colorsByHex.putIfAbsent(strokeHex, strokeValue)
    }
}
