package alanna.figma.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaBoundingBox
import alanna.figma.model.FigmaFrameNode
import alanna.figma.model.FigmaLayoutPositioning
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaPaintType
import alanna.figma.model.FigmaSizedNode
import alanna.figma.model.FigmaVectorNode
import alanna.figma.transform.FigmaIrTransformer.isUnstyledFrame
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.math.abs

/**
 * Collects comparison hints from the raw Figma tree that the IR itself does not hold: the vertical
 * bounds of design sections, the layer bounds used for free positioning, and the shadow layers
 * drawn beneath a surface.
 */
object FigmaDesignHintsCollector {

    // Figma exports a faint paint beneath some shadows so the effect has a shape to follow.
    private const val MAX_SHADOW_FILL_ALPHA = 0.005f

    internal const val COEXTENSIVE_BOUNDS_TOLERANCE_PX = 0.9f

    internal val SURFACE_BACKGROUND_SHAPE_TYPES = setOf("RECTANGLE", "ELLIPSE")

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
        return buildSet {
            parent.children.forEachIndexed { index, child ->
                if (child !is FigmaSizedNode || !isCoextensiveBounds(child.absoluteBoundingBox, bounds)) {
                    return@forEachIndexed
                }
                val isShadow = child is FigmaVectorNode && isShadowRectangle(child) && (
                    child.name.endsWith(":shadow") ||
                        (child.cornerRadius == parent.cornerRadius &&
                            child.rectangleCornerRadii == parent.rectangleCornerRadii)
                    )
                val isSurfaceBackgroundShape = index == 0 &&
                    child.id.isNotBlank() &&
                    isCoveringSurfaceShape(child, parent)
                if (isShadow || isSurfaceBackgroundShape) {
                    add(child.id)
                }
            }
        }
    }

    /**
     * Returns `true` when [child] is a visible coextensive background shape (`RECTANGLE`, `ELLIPSE`,
     * or empty painted `FRAME`) that supplies the surface style of an unfilled multi-child [parent].
     */
    internal fun isCoveringSurfaceShape(child: FigmaNode, parent: FigmaAutoLayoutNode): Boolean {
        if (parent.children.size < 2 || parent.fills?.any { it.visible } == true) return false
        if (child !is FigmaSizedNode || !child.visible) return false
        if (!isCoextensiveBounds(child.absoluteBoundingBox, parent.absoluteBoundingBox)) return false
        return when (child) {
            is FigmaVectorNode -> child.type in SURFACE_BACKGROUND_SHAPE_TYPES
            is FigmaFrameNode -> child.children.none { it.visible } &&
                (child.fills?.any { it.visible } == true || child.strokes?.any { it.visible } == true)
            else -> false
        }
    }

    /**
     * Returns `true` when [child] and [parent] share the same bounding box within [tolerancePx]
     * on all four coordinates (`x`, `y`, `width`, `height`).
     */
    internal fun isCoextensiveBounds(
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
     * Keeps the original top and bottom edges when both can be used to order sections.
     */
    private fun mapVerticalBounds(node: FigmaSizedNode): DesignVerticalBounds? {
        val box = node.absoluteBoundingBox ?: return null
        val top = box.y ?: return null
        val bottom = top + (box.height ?: return null)
        if (!top.isFinite() || !bottom.isFinite() || bottom <= top) return null
        return DesignVerticalBounds(top, bottom)
    }
}
