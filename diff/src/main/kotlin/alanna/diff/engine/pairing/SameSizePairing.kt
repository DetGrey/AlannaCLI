package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.fixedDpOrNull
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.filterVisualComposeNodes
import kotlin.math.abs

/**
 * Width and height in dp.
 */
internal data class FixedSize(val widthDp: Float, val heightDp: Float) {

    /** Returns `true` when both sides are equal apart from rounding in the design. */
    fun isCloseTo(other: FixedSize): Boolean =
        abs(widthDp - other.widthDp) <= ValidationContext.DESIGN_ROUNDING_DP &&
            abs(heightDp - other.heightDp) <= ValidationContext.DESIGN_ROUNDING_DP
}

/**
 * Pairs containers with a fixed size with design layers in a frame without Auto Layout. Such a frame gives no order or
 * spacing to pair by, but the size is still there, e.g. `Box(Modifier.size(44.dp))` and a 44 x 44 frame.
 *
 * Two rules are used:
 * - Containers of one size pair with the layers of that size in drawing order, when there are equally many.
 * - The containers left pair with the layers left in drawing order, when all containers have one size, all layers have
 *   one size and there are equally many of at least two. The code then draws the same thing in another size, e.g.
 *   three tickets of 150dp against three frames of 146dp, and the size is reported.
 *
 * @param compose Free Compose siblings, with `null` for a sibling that has a partner.
 * @param figma Free design siblings, with `null` for a layer that has a partner.
 * @param hints Design hints with the bounds of the layers.
 * @return Pairs of indices, first the one in [compose] and then the one in [figma].
 */
internal fun pairSameSize(
    compose: List<LayoutNode?>,
    figma: List<LayoutNode?>,
    hints: LayoutMatchHints
): List<Pair<Int, Int>> {
    val sizes = compose.map { (it as? ContainerNode)?.let(::fixedSizeOf) }
    val layerSizes = figma.map { (it as? ContainerNode)?.let { layer -> drawnSizeOf(layer, hints) } }
    val pairs = mutableListOf<Pair<Int, Int>>()
    for (size in sizes.filterNotNull().distinct()) {
        val nodes = sizes.indices.filter { sizes[it] == size }
        val layers = layerSizes.indices.filter { layerSizes[it]?.isCloseTo(size) == true && pairs.none { pair -> pair.second == it } }
        if (nodes.size == layers.size) pairs += nodes.zip(layers)
    }

    val nodesLeft = sizes.indices.filter { sizes[it] != null && pairs.none { pair -> pair.first == it } }
    val layersLeft = figma.indices.filter { figma[it] != null && pairs.none { pair -> pair.second == it } }
    if (nodesLeft.size < 2 || nodesLeft.size != layersLeft.size) return pairs
    if (nodesLeft.distinctBy { sizes[it] }.size > 1) return pairs
    val firstLayer = layerSizes[layersLeft.first()] ?: return pairs
    return if (layersLeft.all { layerSizes[it]?.isCloseTo(firstLayer) == true }) pairs + nodesLeft.zip(layersLeft) else pairs
}

/**
 * Returns `true` when exactly one frame in [figma] has the fixed size of [node], so the two can be paired as a whole.
 */
internal fun hasOneLayerOfSameSize(node: LayoutNode, figma: List<LayoutNode>, hints: LayoutMatchHints): Boolean {
    val size = fixedSizeOf(node) ?: return false
    return figma.count { it is ContainerNode && drawnSizeOf(it, hints)?.isCloseTo(size) == true } == 1
}

/**
 * Returns the fixed size of [node]. A box that draws nothing has the size of the only content it always shows, e.g.
 * `Box { Box(Modifier.size(44.dp)); if (hasNews) Badge() }`.
 */
private fun fixedSizeOf(node: LayoutNode): FixedSize? {
    if (node !is ContainerNode && node !is LeafNode) return null
    val width = node.constraints.horizontal.fixedDpOrNull()
    val height = node.constraints.vertical.fixedDpOrNull()
    if (width != null && height != null) return FixedSize(width, height)
    if (node !is ContainerNode || !node.style.isUnset) return null
    val shown = filterVisualComposeNodes(node.children).filterNot { it.isOptional }
    return (shown.singleOrNull() as? ContainerNode)?.let(::fixedSizeOf)
}

/** Returns the size [layer] has on the canvas, or `null` when the design does not give it. */
private fun drawnSizeOf(layer: LayoutNode, hints: LayoutMatchHints): FixedSize? =
    hints.findDesignBounds(layer)?.let { FixedSize(it.width, it.height) }
