package alanna.figma.transform

import alanna.core.ir.IrValue
import alanna.core.ir.Spacing
import alanna.core.ir.knownValue
import alanna.figma.model.FigmaAutoLayoutNode
import alanna.figma.model.FigmaLayoutMode
import alanna.figma.model.FigmaLayoutSizing
import alanna.figma.model.FigmaLayoutWrap
import alanna.figma.model.FigmaNode
import alanna.figma.model.FigmaSizedNode

/**
 * Adds the space taken by empty frames to the gaps of an Auto Layout frame. A designer may place a frame without
 * content or paint between two layers, in the same way as `Spacer(Modifier.height(8.dp))` in the code. The frame draws
 * nothing, so it is not a child in the IR, but the distance it makes is. For example, `[picture, empty 8dp, title]`
 * with a 4dp gap has 16dp between the picture and the title. A layer with opacity 0 is read in the same way.
 *
 * An empty frame that fills the remaining space makes a distance that depends on the screen, so that gap has no fixed
 * value. An empty frame before the first or after the last layer is left out, because it is not between two layers.
 *
 * @param parent Auto Layout frame that holds the layers.
 * @param emptyFrames Visible children of [parent] that draw nothing and are left out of the IR.
 * @param spacing Gap set on [parent].
 * @return The distance between the remaining children, or [spacing] when no empty frame lies between them, the frame
 *   wraps its children or a size is missing.
 */
internal fun addEmptyFramesToGaps(
    parent: FigmaAutoLayoutNode,
    emptyFrames: List<FigmaNode>,
    spacing: IrValue<Spacing>
): IrValue<Spacing> {
    if (emptyFrames.isEmpty() || parent.layoutWrap == FigmaLayoutWrap.WRAP) return spacing
    val gapDp = (spacing.knownValue() as? Spacing.Uniform)?.valueDp ?: return spacing
    val gaps = mutableListOf<Float?>()
    // Distance since the last layer that draws something, or `null` when it depends on the screen.
    var distanceDp: Float? = gapDp
    var hasLayerBefore = false
    for (child in parent.children.filter { takesSpaceIn(parent, it) }) {
        if (emptyFrames.none { it === child }) {
            if (hasLayerBefore) gaps.add(distanceDp)
            hasLayerBefore = true
            distanceDp = gapDp
        } else if (isFlexible(child, parent)) {
            distanceDp = null
        } else {
            val sizeDp = lengthAlong(parent, child) ?: return spacing
            distanceDp = distanceDp?.let { it + sizeDp + gapDp }
        }
    }
    val firstGap = gaps.firstOrNull()
    return when {
        gaps.all { it == gapDp } -> spacing
        firstGap != null && gaps.all { it == firstGap } -> IrValue.Known(Spacing.Uniform(firstGap))
        else -> IrValue.Known(Spacing.Variable(gaps))
    }
}

/** Returns `true` when [child] is not turned off and is placed in the flow of [parent], not on top of it. */
private fun takesSpaceIn(parent: FigmaAutoLayoutNode, child: FigmaNode): Boolean =
    child.visible &&
        !(child is FigmaSizedNode && FigmaIrTransformer.isAbsoluteOverlayInAutoLayout(child, parent.layoutMode, isRoot = false))

/** Returns `true` when [child] takes the space that is left in the direction of [parent]. */
private fun isFlexible(child: FigmaNode, parent: FigmaAutoLayoutNode): Boolean {
    if (child !is FigmaSizedNode) return false
    val sizing = if (parent.layoutMode == FigmaLayoutMode.VERTICAL) child.layoutSizingVertical else child.layoutSizingHorizontal
    return sizing == FigmaLayoutSizing.FILL || (child.layoutGrow ?: 0f) > 0f
}

/** Reads the measured size of [child] in the direction of [parent]. */
private fun lengthAlong(parent: FigmaAutoLayoutNode, child: FigmaNode): Float? {
    val bounds = (child as? FigmaSizedNode)?.absoluteBoundingBox ?: return null
    return if (parent.layoutMode == FigmaLayoutMode.VERTICAL) bounds.height else bounds.width
}
